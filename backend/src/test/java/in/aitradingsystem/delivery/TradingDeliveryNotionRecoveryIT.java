package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** Real PostgreSQL projection/recovery; HTTP doubles never reach Notion. */
@Transactional
class TradingDeliveryNotionRecoveryIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired TradingDeliveryProgressService progress;
    @Autowired TradingDeliveryNotionProjectionAudit audit;
    private final ObjectMapper json=new ObjectMapper();

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status,String body,Map<String,List<String>> headers) {
        HttpResponse<String> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(headers,(a,b)->true));
        return response;
    }

    private TradingDeliveryNotionSyncWorker worker(HttpClient http,Instant now) {
        return new TradingDeliveryNotionSyncWorker(progress,jdbc,json,
            Clock.fixed(now,ZoneOffset.UTC),"fixture-token-never-sent",http);
    }

    @Test void successfulPatchWithoutMatchingReadbackCannotProveParity() throws Exception {
        progress.record("SH-01",new TradingDeliveryProgressService.Request(UUID.randomUUID(),0,1,
            "IN_PROGRESS","CI","https://github.com/operationReact/AiTradingSystem/pull/2174",
            "a".repeat(40),"TEST_FIXTURE"));
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String stale="""
            {"object":"page","id":"42736a82-8cb6-8181-b0f0-dd82bb34a2e1","in_trash":false,
             "properties":{"Ticket":{"type":"rich_text","rich_text":[{"type":"text","plain_text":"SH-01"}]},
             "Status":{"type":"select","select":{"name":"Backlog"}},
             "Evidence":{"type":"rich_text","rich_text":[]}}}
            """;
        HttpClient http=mock(HttpClient.class);
        doReturn(response(200,stale,Map.of()),response(200,"",Map.of()),response(200,stale,Map.of()))
            .when(http).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var worker=worker(http,now);
        try { worker.synchronize(); } finally { worker.close(); }
        verify(http,times(3)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_notion_sync WHERE ticket_id='SH-01'")
            .query(String.class).single()).isEqualTo("RETRY");
        assertThat(audit.inspect(now.plusSeconds(1))).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,0));
        assertThat(progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-01"))
            .findFirst().orElseThrow().status()).isEqualTo("IN_PROGRESS");
    }

    @Test void currentReadbackHashMustMatchLatestReceiptAndCannotBeFutureDated() {
        var first=progress.record("SH-01",new TradingDeliveryProgressService.Request(UUID.randomUUID(),0,1,
            "IN_PROGRESS","CI","https://github.com/operationReact/AiTradingSystem/pull/2174",
            "a".repeat(40),"TEST_FIXTURE"));
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var ticket=progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-01"))
            .findFirst().orElseThrow();
        jdbc.sql("""
            INSERT INTO trading_delivery_notion_sync(ticket_id,projection_hash,last_attempt_at,last_success_at,status)
            VALUES('SH-01',:hash,:at,:at,'SYNCED')
            """).param("hash",TradingDeliveryNotionSyncWorker.projectionHash(ticket))
            .param("at",java.sql.Timestamp.from(now)).update();
        assertThat(audit.inspect(now.minusSeconds(1))).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,0));
        assertThat(audit.inspect(now)).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,1));
        progress.record("SH-01",new TradingDeliveryProgressService.Request(UUID.randomUUID(),first.sequence(),1,
            "IN_PROGRESS","CI","https://github.com/operationReact/AiTradingSystem/pull/2175",
            "b".repeat(40),"TEST_FIXTURE"));
        assertThat(audit.inspect(now.plusSeconds(1))).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,0));
    }

    @Test void providerCooldownSurvivesWorkerRestartAndSyncedProjectionIsNotDuplicated() throws Exception {
        progress.record("SH-01",new TradingDeliveryProgressService.Request(UUID.randomUUID(),0,1,
            "IN_PROGRESS","CI","https://github.com/operationReact/AiTradingSystem/pull/2174",
            "a".repeat(40),"TEST_FIXTURE"));
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        HttpClient limited=mock(HttpClient.class);
        doReturn(response(429,"",Map.of("Retry-After",List.of("600"))))
            .when(limited).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var first=worker(limited,now);
        try { first.synchronize(); } finally { first.close(); }
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_notion_sync WHERE ticket_id='SH-01'")
            .query(String.class).single()).isEqualTo("RETRY");
        assertThat(jdbc.sql("SELECT retry_after FROM trading_delivery_notion_control WHERE id=1")
            .query((rs,n)->rs.getTimestamp(1).toInstant()).single()).isEqualTo(now.plusSeconds(600));

        HttpClient restarted=mock(HttpClient.class);
        var second=worker(restarted,now.plusSeconds(100));
        try { second.synchronize(); } finally { second.close(); }
        verifyNoInteractions(restarted);

        String page="""
            {"object":"page","id":"42736a82-8cb6-8181-b0f0-dd82bb34a2e1","archived":false,
             "in_trash":false,"properties":{"Ticket":{"type":"rich_text","rich_text":[
             {"type":"text","plain_text":"SH-01"}]},
             "Status":{"type":"select","select":null},
             "Evidence":{"type":"rich_text","rich_text":[]}}}
            """;
        var ticket=progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-01"))
            .findFirst().orElseThrow();
        var desired=json.valueToTree(TradingDeliveryNotionSyncWorker.projection(ticket,"select"));
        var matchedPage=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(page);
        var matchedProps=(com.fasterxml.jackson.databind.node.ObjectNode)matchedPage.path("properties");
        matchedProps.putObject("Status").put("type","select").putObject("select")
            .put("name",desired.at("/properties/Status/select/name").asText());
        matchedProps.putObject("Evidence").put("type","rich_text").putArray("rich_text")
            .addObject().put("type","text")
            .put("plain_text",desired.at("/properties/Evidence/rich_text/0/text/content").asText());
        String confirmed=json.writeValueAsString(matchedPage);
        HttpClient available=mock(HttpClient.class);
        doReturn(response(200,page,Map.of()),response(200,"",Map.of()),response(200,confirmed,Map.of()))
            .when(available).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var third=worker(available,now.plusSeconds(601));
        try { third.synchronize(); } finally { third.close(); }
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_notion_sync WHERE ticket_id='SH-01'")
            .query(String.class).single()).isEqualTo("SYNCED");
        verify(available,times(3)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        assertThat(audit.inspect(now.plusSeconds(602))).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,1));
        assertThat(audit.inspect(now.plusSeconds(601+21600))).isEqualTo(new TradingDeliveryNotionProjectionAudit.Summary(1,0));

        HttpClient duplicate=mock(HttpClient.class);
        var fourth=worker(duplicate,now.plusSeconds(700));
        try { fourth.synchronize(); } finally { fourth.close(); }
        verifyNoInteractions(duplicate);
        assertThat(progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-01"))
            .findFirst().orElseThrow().status()).isEqualTo("IN_PROGRESS");

        // A remote edit is repaired without importing the external status.
        var drifted=json.readTree(page);
        var properties=(com.fasterxml.jackson.databind.node.ObjectNode)drifted.path("properties");
        properties.putObject("Status").put("type","select").putObject("select").put("name","Verified");
        properties.putObject("Evidence").put("type","rich_text").putArray("rich_text")
            .addObject().put("type","text").put("plain_text","external edit");
        HttpClient drift=mock(HttpClient.class);
        doReturn(response(200,json.writeValueAsString(drifted),Map.of()),response(200,"",Map.of()),
            response(200,confirmed,Map.of()))
            .when(drift).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var fifth=worker(drift,now.plusSeconds(601+21600));
        try { fifth.synchronize(); } finally { fifth.close(); }
        var requests=org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(drift,times(3)).send(requests.capture(),any(HttpResponse.BodyHandler.class));
        assertThat(requests.getAllValues()).extracting(HttpRequest::method).containsExactly("GET","PATCH","GET");

        // Matching projections are checked without a duplicate PATCH.
        ((com.fasterxml.jackson.databind.node.ObjectNode)properties.at("/Status/select"))
            .put("name",desired.at("/properties/Status/select/name").asText());
        ((com.fasterxml.jackson.databind.node.ObjectNode)properties.at("/Evidence/rich_text/0"))
            .put("plain_text",desired.at("/properties/Evidence/rich_text/0/text/content").asText());
        HttpClient current=mock(HttpClient.class);
        doReturn(response(200,json.writeValueAsString(drifted),Map.of()))
            .when(current).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var sixth=worker(current,now.plusSeconds(601+43200));
        try { sixth.synchronize(); } finally { sixth.close(); }
        verify(current,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));

        // A changed identity is blocked instead of being patched.
        ((com.fasterxml.jackson.databind.node.ObjectNode)properties.at("/Ticket/rich_text/0"))
            .put("plain_text","SH-02");
        HttpClient wrong=mock(HttpClient.class);
        doReturn(response(200,json.writeValueAsString(drifted),Map.of()))
            .when(wrong).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var seventh=worker(wrong,now.plusSeconds(601+64800));
        try { seventh.synchronize(); } finally { seventh.close(); }
        verify(wrong,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_notion_sync WHERE ticket_id='SH-01'")
            .query(String.class).single()).isEqualTo("BLOCKED");
        assertThat(progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-01"))
            .findFirst().orElseThrow().status()).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_event WHERE ticket_id='SH-01'")
            .query(Long.class).single()).isEqualTo(1L);

        // Correct ticket identity but incompatible property types: fail closed.
        ((com.fasterxml.jackson.databind.node.ObjectNode)properties.at("/Ticket/rich_text/0"))
            .put("plain_text","SH-01");
        ((com.fasterxml.jackson.databind.node.ObjectNode)properties.path("Status")).put("type","number");
        HttpClient incompatible=mock(HttpClient.class);
        doReturn(response(200,json.writeValueAsString(drifted),Map.of()))
            .when(incompatible).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var eighth=worker(incompatible,now.plusSeconds(601+64800+1801));
        try { eighth.synchronize(); } finally { eighth.close(); }
        verify(incompatible,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_notion_sync WHERE ticket_id='SH-01'")
            .query(String.class).single()).isEqualTo("BLOCKED");
    }
}
