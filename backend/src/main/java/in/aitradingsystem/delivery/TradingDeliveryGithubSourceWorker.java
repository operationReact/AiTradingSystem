package in.aitradingsystem.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Public repository metadata only, fixed HTTPS origin, no credentials or trading APIs.
 * Runs for the exact observing release; CI success is never ticket acceptance. */
@Component
public class TradingDeliveryGithubSourceWorker {
    private static final String REPO="operationReact/AiTradingSystem";
    private static final String API="https://api.github.com/repos/"+REPO;
    private static final Logger LOG=LoggerFactory.getLogger(TradingDeliveryGithubSourceWorker.class);
    private final JdbcClient jdbc;
    private final TradingDeliveryExternalSourceService sources;
    private final ObjectMapper json;
    private final Clock clock;
    private final String revision;
    private final HttpClient http;
    private final AtomicBoolean busy=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon().name("delivery-github-source").factory());

    @org.springframework.beans.factory.annotation.Autowired
    public TradingDeliveryGithubSourceWorker(JdbcClient jdbc,TradingDeliveryExternalSourceService sources,
            ObjectMapper json,Clock clock,@Value("${APP_BUILD_REVISION:}") String revision) {
        this(jdbc,sources,json,clock,revision,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build());
    }
    TradingDeliveryGithubSourceWorker(JdbcClient jdbc,TradingDeliveryExternalSourceService sources,
            ObjectMapper json,Clock clock,String revision,HttpClient http) {
        this.jdbc=jdbc;this.sources=sources;this.json=json;this.clock=clock;this.revision=revision;this.http=http;
    }
    @Scheduled(initialDelay=60000,fixedDelay=600000)
    public void tick() {
        if(!revision.matches("[0-9a-f]{40}") || !busy.compareAndSet(false,true)) return;
        executor.execute(()->{
            try { synchronize(); }
            catch(Exception failure) {
                LOG.warn("Delivery GitHub source capture unavailable");
                state("UNAVAILABLE",clock.instant().plusSeconds(600));
            } finally { busy.set(false); }
        });
    }
    @PreDestroy void close() { executor.shutdownNow(); }

    void synchronize() throws Exception {
        if(!revision.matches("[0-9a-f]{40}")) return;
        // Atomic lease and persisted cooldown survive process/worker restart.
        int claimed=jdbc.sql("""
            UPDATE trading_delivery_github_control SET retry_after=:next,last_checked_at=:now
            WHERE id=1 AND retry_after<=:now
            """).param("next",java.sql.Timestamp.from(clock.instant().plusSeconds(600)))
            .param("now",java.sql.Timestamp.from(clock.instant())).update();
        if(claimed==0) return;
        JsonNode prs=get("/commits/"+revision+"/pulls?per_page=100");
        if(prs==null) return;
        if(!prs.isArray()) throw new IllegalStateException("Invalid GitHub PR response");
        for(JsonNode pr:prs) if(validPull(pr,revision,clock.instant())) {
            sources.record("GITHUB_MERGED_PR",pr.path("html_url").asText(),revision,
                Instant.parse(pr.path("merged_at").asText()),1);
        }
        JsonNode runs=get("/actions/runs?head_sha="+revision+"&per_page=100");
        if(runs==null) return;
        if(!runs.path("workflow_runs").isArray()) throw new IllegalStateException("Invalid GitHub runs response");
        for(JsonNode run:runs.path("workflow_runs")) if(validRun(run,revision,clock.instant())) {
            String kind=".github/workflows/ec2-paper-ssm-app-deploy.yml".equals(run.path("path").asText())
                ?"GITHUB_DEPLOYMENT_WORKFLOW":"GITHUB_CI";
            sources.record(kind,run.path("html_url").asText(),revision,
                Instant.parse(run.path("updated_at").asText()),run.path("run_attempt").asInt());
        }
        state("AVAILABLE",clock.instant().plusSeconds(600));
    }
    private JsonNode get(String path) throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create(API+path)).timeout(Duration.ofSeconds(10))
            .header("Accept","application/vnd.github+json").header("User-Agent","MintTick-Delivery-Evidence/1")
            .GET().build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()==429 || response.statusCode()==403) {
            Instant next=clock.instant().plusSeconds(3600);
            String retry=response.headers().firstValue("Retry-After").orElse(null);
            try { if(retry!=null) next=clock.instant().plusSeconds(Math.clamp(Long.parseLong(retry),60,86400)); }
            catch(NumberFormatException ignored) { /* Conservative durable backoff. */ }
            state("RATE_LIMITED",next);return null;
        }
        if(response.statusCode()!=200) throw new IllegalStateException("GitHub source unavailable");
        return json.readTree(response.body());
    }
    private void state(String status,Instant next) {
        jdbc.sql("UPDATE trading_delivery_github_control SET status=:status,retry_after=:next,last_checked_at=:now WHERE id=1")
            .param("status",status).param("next",java.sql.Timestamp.from(next))
            .param("now",java.sql.Timestamp.from(clock.instant())).update();
    }
    static boolean validPull(JsonNode pr,String revision,Instant now) {
        return REPO.equals(pr.at("/base/repo/full_name").asText())
            && List.of("dev","main").contains(pr.at("/base/ref").asText())
            && revision.equals(pr.path("merge_commit_sha").asText())
            && "closed".equals(pr.path("state").asText())
            && pr.path("number").canConvertToLong() && pr.path("number").asLong()>0
            && ("https://github.com/"+REPO+"/pull/"+pr.path("number").asLong()).equals(pr.path("html_url").asText())
            && past(pr.path("merged_at").asText(),now);
    }
    static boolean validRun(JsonNode run,String revision,Instant now) {
        return REPO.equals(run.at("/repository/full_name").asText())
            && revision.equals(run.path("head_sha").asText())
            && List.of("dev","main").contains(run.path("head_branch").asText())
            && "completed".equals(run.path("status").asText()) && "success".equals(run.path("conclusion").asText())
            && run.path("path").asText().startsWith(".github/workflows/")
            && run.path("id").canConvertToLong() && run.path("id").asLong()>0 && run.path("run_attempt").asInt()>0
            && ("https://github.com/"+REPO+"/actions/runs/"+run.path("id").asLong()).equals(run.path("html_url").asText())
            && past(run.path("updated_at").asText(),now);
    }
    private static boolean past(String value,Instant now) {
        try { return !Instant.parse(value).isAfter(now); }
        catch(RuntimeException invalid) { return false; }
    }
}
