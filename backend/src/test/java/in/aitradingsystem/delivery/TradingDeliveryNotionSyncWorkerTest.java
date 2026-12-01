package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TradingDeliveryNotionSyncWorkerTest {
    @Test void retryAfterSupportsDeltaAndDateWithSafeBounds() {
        Instant now=Instant.parse("2026-11-30T12:00:00Z");
        assertThat(TradingDeliveryNotionSyncWorker.retryAt("600",now)).isEqualTo(now.plusSeconds(600));
        assertThat(TradingDeliveryNotionSyncWorker.retryAt("Mon, 30 Nov 2026 12:10:00 GMT",now))
            .isEqualTo(now.plusSeconds(600));
        for(String invalid:List.of("invalid","-1","0","Sun, 29 Nov 2026 12:00:00 GMT"))
            assertThat(TradingDeliveryNotionSyncWorker.retryAt(invalid,now)).isEqualTo(now.plusSeconds(300));
        assertThat(TradingDeliveryNotionSyncWorker.retryAt(null,now)).isEqualTo(now.plusSeconds(300));
        assertThat(TradingDeliveryNotionSyncWorker.retryAt("999999999",now)).isEqualTo(now.plusSeconds(86400));
    }
    private static final String ID="42736a828cb68153aff9ce222b6253b2";
    private final ObjectMapper json=new ObjectMapper();

    private ObjectNode page(String ticket) {
        var root=json.createObjectNode();
        root.put("object","page").put("id","42736a82-8cb6-8153-aff9-ce222b6253b2")
            .put("archived",false).put("in_trash",false);
        var property=root.putObject("properties").putObject("Ticket");
        property.put("type","rich_text").putArray("rich_text")
            .addObject().put("type","text").put("plain_text",ticket);
        return root;
    }

    @Test void changedProjectionVersionRetriesPreviouslyBlockedPageImmediately() {
        Instant attempted=Instant.parse("2026-12-01T12:00:00Z");
        assertThat(TradingDeliveryNotionSyncWorker.shouldSkipRetry(
            "identity-v5","identity-v4","BLOCKED",attempted,attempted.plusSeconds(1))).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.shouldSkipRetry(
            "identity-v5","identity-v5","BLOCKED",attempted,attempted.plusSeconds(1))).isTrue();
        assertThat(TradingDeliveryNotionSyncWorker.shouldSkipRetry(
            "identity-v5","identity-v5","RETRY",attempted,attempted.plusSeconds(120))).isTrue();
        assertThat(TradingDeliveryNotionSyncWorker.shouldSkipRetry(
            "identity-v5","identity-v5","SYNCED",attempted,attempted.plusSeconds(3600))).isTrue();
        assertThat(TradingDeliveryNotionSyncWorker.shouldSkipRetry(
            "identity-v5","identity-v5","SYNCED",attempted,attempted.plusSeconds(21600))).isFalse();
    }

    @Test void exactStableTicketAndPageIdentityRequired() {
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-02"),ID,"SH-02")).isTrue();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-01"),ID,"SH-02")).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-02"),"a".repeat(32),"SH-02")).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-02 "),ID,"SH-02")).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-02").put("archived",true),ID,"SH-02")).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(page("SH-02").put("in_trash",true),ID,"SH-02")).isFalse();
        var currentApiPage=page("SH-02");
        currentApiPage.remove("archived");
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(currentApiPage,ID,"SH-02")).isTrue();
        var legacyApiPage=page("SH-02");
        legacyApiPage.remove("in_trash");
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(legacyApiPage,ID,"SH-02")).isTrue();
        var noActiveState=page("SH-02");
        noActiveState.remove("archived");
        noActiveState.remove("in_trash");
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(noActiveState,ID,"SH-02")).isFalse();
        var malformed=page("SH-02");
        malformed.remove("properties");
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(malformed,ID,"SH-02")).isFalse();
        assertThat(TradingDeliveryNotionSyncWorker.matchesTicketPage(null,ID,"SH-02")).isFalse();
    }

    @Test void projectsEffectiveStatusNotHistoricalReceiptState() {
        var receipt=new TradingDeliveryProgressService.Receipt(42,UUID.randomUUID(),"SH-02",1,
            "VERIFIED","REVIEW","https://github.com/operationReact/AiTradingSystem/pull/2166",
            "a".repeat(40),"ACCEPTED",Instant.EPOCH);
        var ticket=new TradingDeliveryProgressService.Ticket("SH-02","SHARED","SH-02","ledger","criteria",
            "https://app.notion.com/"+ID,1,List.of("SH-01"),"BLOCKED","DEPENDENCY_REVIEW_REQUIRED:SH-01",receipt);
        var projected=json.valueToTree(TradingDeliveryNotionSyncWorker.projection(ticket));
        assertThat(projected.path("properties").size()).isEqualTo(2);
        assertThat(projected.at("/properties/Status/status/name").asText()).isEqualTo("Blocked");
        assertThat(projected.at("/properties/Evidence/rich_text/0/text/content").asText())
            .contains("DB receipt 42","DEPENDENCY_REVIEW_REQUIRED:SH-01");
        for(String type:List.of("status","select")) {
            var remote=page("SH-02");
            var props=(ObjectNode)remote.path("properties");
            props.putObject("Status").put("type",type).putObject(type).put("name","Blocked");
            var desired=json.valueToTree(TradingDeliveryNotionSyncWorker.projection(ticket,type));
            props.putObject("Evidence").put("type","rich_text").putArray("rich_text").addObject()
                .put("type","text").put("plain_text",desired.at("/properties/Evidence/rich_text/0/text/content").asText());
            assertThat(TradingDeliveryNotionSyncWorker.mirrorStatusType(remote)).isEqualTo(type);
            assertThat(desired.at("/properties/Status/"+type+"/name").asText()).isEqualTo("Blocked");
            assertThat(TradingDeliveryNotionSyncWorker.matchesProjection(remote,desired)).isTrue();
            ((ObjectNode)props.path("Status").path(type)).put("name","Verified");
            assertThat(TradingDeliveryNotionSyncWorker.matchesProjection(remote,desired)).isFalse();
            ((ObjectNode)props.path("Evidence")).put("type","number");
            assertThat(TradingDeliveryNotionSyncWorker.mirrorStatusType(remote)).isNull();
        }
        assertThat(TradingDeliveryNotionSyncWorker.mirrorStatusType(page("SH-02"))).isNull();
    }
}
