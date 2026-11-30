package in.aitradingsystem.delivery;

import static org.assertj.core.api.Assertions.*;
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
import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class TradingDeliveryExternalSourceIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired TradingDeliveryExternalSourceService sources;
    @Autowired TradingDeliveryProgressService progress;
    private static final String SHA="c".repeat(40),REF="https://github.com/operationReact/AiTradingSystem/actions/runs/123";
    @Test void sourceCaptureIsAppendOnlyIdempotentAndPreservesManualReview() {
        var review=progress.record("SH-06",new TradingDeliveryProgressService.Request(UUID.randomUUID(),0,1,
            "IN_PROGRESS","CI",REF,SHA,"MANUAL_RELEASE_REVIEW_PENDING"));
        Instant at=Instant.now().minusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        assertThat(sources.record("GITHUB_CI",REF,SHA,at,1)).isTrue();
        assertThat(sources.record("GITHUB_CI",REF,SHA,at,1)).isFalse();
        assertThatThrownBy(()->sources.record("GITHUB_CI",REF,SHA,at.minusSeconds(1),1))
            .hasMessageContaining("Conflicting");
        assertThat(progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-06")).findFirst().orElseThrow().receipt()).isEqualTo(review);
        assertThat(progress.snapshot().tradingAuthority()).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_external_source").query(Long.class).single()).isEqualTo(1L);
    }
    @Test void invalidSourceCannotCreateProgress() {
        assertThatThrownBy(()->sources.record("INDEPENDENT_CERTIFICATION",REF,SHA,Instant.now(),1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->sources.record("GITHUB_CI","https://example.test/123",SHA,Instant.now(),1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_external_source").query(Long.class).single()).isZero();
    }
    @Test void completedProviderRunProducesOnlyInitialProgressAndSurvivesRestart() throws Exception {
        HttpClient http=mock(HttpClient.class);
        @SuppressWarnings("unchecked") HttpResponse<String> prs=mock(HttpResponse.class);
        @SuppressWarnings("unchecked") HttpResponse<String> runs=mock(HttpResponse.class);
        when(prs.statusCode()).thenReturn(200);when(prs.body()).thenReturn("[]");
        when(runs.statusCode()).thenReturn(200);
        String at=Instant.now().minusSeconds(120).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        when(runs.body()).thenReturn("""
            {"workflow_runs":[{"id":123,"html_url":"%s","head_sha":"%s","head_branch":"main",
            "repository":{"full_name":"operationReact/AiTradingSystem"},"status":"completed","conclusion":"success",
            "path":".github/workflows/ec2-paper-ssm-app-deploy.yml","run_attempt":1,"updated_at":"%s"}]}
            """.formatted(REF,SHA,at));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenReturn(prs,runs,prs,runs);
        Clock clock=Clock.fixed(Instant.now(),ZoneOffset.UTC);
        var worker=new TradingDeliveryGithubSourceWorker(jdbc,sources,new ObjectMapper(),clock,SHA,http);
        worker.synchronize();worker.close();
        var receipt=progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-06")).findFirst().orElseThrow().receipt();
        assertThat(receipt.state()).isEqualTo("IN_PROGRESS");
        assertThat(receipt.evidenceRef()).isEqualTo(REF);
        jdbc.sql("UPDATE trading_delivery_github_control SET retry_after='-infinity' WHERE id=1").update();
        var restarted=new TradingDeliveryGithubSourceWorker(jdbc,sources,new ObjectMapper(),clock,SHA,http);
        restarted.synchronize();restarted.close();
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_external_source").query(Long.class).single()).isEqualTo(1L);
        assertThat(progress.snapshot().tickets().stream().filter(t->t.id().equals("SH-06")).findFirst().orElseThrow().receipt()).isEqualTo(receipt);
    }
    @Test void externalSourceRowsCannotBeRewritten() {
        sources.record("GITHUB_CI",REF,SHA,Instant.now().minusSeconds(60),1);
        assertThatThrownBy(()->jdbc.sql("UPDATE trading_delivery_external_source SET source_kind='GITHUB_MERGED_PR'").update())
            .hasMessageContaining("append-only");
    }
    @Test void providerRateLimitPersistsAcrossWorkerRestart() throws Exception {
        HttpClient http=mock(HttpClient.class);
        @SuppressWarnings("unchecked") HttpResponse<String> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(429);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Retry-After",List.of("1200")),(a,b)->true));
        when(http.send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any())).thenReturn(response);
        Clock clock=Clock.fixed(Instant.now(),ZoneOffset.UTC);
        var worker=new TradingDeliveryGithubSourceWorker(jdbc,sources,new ObjectMapper(),clock,SHA,http);
        worker.synchronize();worker.close();
        var restarted=new TradingDeliveryGithubSourceWorker(jdbc,sources,new ObjectMapper(),clock,SHA,http);
        restarted.synchronize();restarted.close();
        verify(http,times(1)).send(any(HttpRequest.class),org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
        assertThat(jdbc.sql("SELECT status FROM trading_delivery_github_control WHERE id=1").query(String.class).single()).isEqualTo("RATE_LIMITED");
        assertThat(jdbc.sql("SELECT count(*) FROM trading_delivery_external_source").query(Long.class).single()).isZero();
    }
}
