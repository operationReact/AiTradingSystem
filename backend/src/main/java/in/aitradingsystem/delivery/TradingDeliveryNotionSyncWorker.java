package in.aitradingsystem.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Optional one-way status mirror. Reads page identity before writing; never imports
 * Notion statuses into the canonical ledger. Only recorded ticket receipts drive writes. */
@Component
@ConditionalOnProperty(name="MINTTICK_DELIVERY_NOTION_SYNC_ENABLED",havingValue="true")
public class TradingDeliveryNotionSyncWorker {
    private static final Logger LOG=LoggerFactory.getLogger(TradingDeliveryNotionSyncWorker.class);
    private static final Pattern PAGE=Pattern.compile("^https://app\\.notion\\.com/(?:p/)?([a-f0-9]{32})(?:\\?pvs=204)?$");
    private final TradingDeliveryProgressService progress;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final String token;
    private final HttpClient http;
    private final ExecutorService executor=Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon().name("delivery-notion-sync").factory());
    private final AtomicBoolean busy=new AtomicBoolean();

    @org.springframework.beans.factory.annotation.Autowired
    public TradingDeliveryNotionSyncWorker(TradingDeliveryProgressService progress,JdbcClient jdbc,
        ObjectMapper json,Clock clock,@Value("${MINTTICK_DELIVERY_NOTION_TOKEN:}") String token) {
        this(progress,jdbc,json,clock,token,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    TradingDeliveryNotionSyncWorker(TradingDeliveryProgressService progress,JdbcClient jdbc,
        ObjectMapper json,Clock clock,String token,HttpClient http) {
        this.progress=progress;this.jdbc=jdbc;this.json=json;this.clock=clock;this.token=token;
        this.http=http;
    }

    @Scheduled(initialDelay=30000,fixedDelay=120000)
    public void tick() {
        if(token.isBlank() || !busy.compareAndSet(false,true)) return;
        executor.execute(()->{
            try { synchronize(); }
            catch(Exception unavailable) { LOG.warn("Trading delivery Notion synchronization unavailable"); }
            finally { busy.set(false); }
        });
    }
    @PreDestroy void close() { executor.shutdownNow(); }

    // Recheck remote identity and projection even when the canonical receipt is unchanged.
    static final Duration RECONCILE_INTERVAL=Duration.ofHours(6);
    private record SyncState(String hash,String status,Instant lastAttempt) {}

    /** Reconcile immediately when the versioned projection changes; otherwise apply bounded retry delay. */
    static boolean shouldSkipRetry(String hash,String priorHash,String priorStatus,Instant lastAttempt,Instant now) {
        if(!hash.equals(priorHash)) return false;
        if("SYNCED".equals(priorStatus)) return now.isBefore(lastAttempt.plus(RECONCILE_INTERVAL));
        long wait="BLOCKED".equals(priorStatus)?1800:300;
        return now.isBefore(lastAttempt.plusSeconds(wait));
    }
    void synchronize() throws Exception {
        Instant permitted=jdbc.sql("SELECT retry_after FROM trading_delivery_notion_control WHERE id=1")
            .query((rs,n)->rs.getTimestamp(1).toInstant()).single();
        if(clock.instant().isBefore(permitted)) return;
        var snapshot=progress.snapshot();
        int attempted=0;
        for(var ticket:snapshot.tickets()) {
            if(ticket.receipt()==null) continue; // Do not overwrite planning-only Notion statuses.
            var match=PAGE.matcher(ticket.notionUrl());
            if(!match.matches()) continue;
            String hash=projectionHash(ticket);
            var previous=jdbc.sql("""
                SELECT projection_hash,status,last_attempt_at FROM trading_delivery_notion_sync WHERE ticket_id=:ticket
                """).param("ticket",ticket.id()).query((rs,n)->new SyncState(
                    rs.getString(1),rs.getString(2),rs.getTimestamp(3).toInstant())).optional();
            Instant now=clock.instant();
            if(previous.isPresent()) {
                var prior=previous.get();
                if(shouldSkipRetry(hash,prior.hash(),prior.status(),prior.lastAttempt(),now)) continue;
            }
            URI page=URI.create("https://api.notion.com/v1/pages/"+match.group(1));
            int code;
            String retryHeader=null;
            try {
                var identity=http.send(pageRequest(page).GET().build(),HttpResponse.BodyHandlers.ofString());
                code=identity.statusCode();
                retryHeader=identity.headers().firstValue("Retry-After").orElse(null);
                if(code==200) {
                    // A changed URL, deleted page, or wrong Ticket property must never receive a PATCH.
                    JsonNode remote=json.readTree(identity.body());
                    if(!matchesTicketPage(remote,match.group(1),ticket.id())) {
                        code=409;
                        LOG.warn("Trading delivery Notion ticket identity mismatch: {}",ticket.id());
                    } else {
                        String type=mirrorStatusType(remote);
                        if(type==null) {
                            code=409;
                            LOG.warn("Trading delivery Notion schema mismatch: {}",ticket.id());
                        } else {
                            String payload=json.writeValueAsString(projection(ticket,type));
                            if(!matchesProjection(remote,json.readTree(payload))) {
                                var request=pageRequest(page).header("Content-Type","application/json")
                                    .method("PATCH",HttpRequest.BodyPublishers.ofString(payload)).build();
                                var patched=http.send(request,HttpResponse.BodyHandlers.discarding());
                                code=patched.statusCode();
                                retryHeader=patched.headers().firstValue("Retry-After").orElse(null);
                                if(code==200) {
                                    // A successful write is not proof of persisted remote equality.
                                    // Re-read the same active, stable ticket before recording SYNCED.
                                    var readback=http.send(pageRequest(page).GET().build(),HttpResponse.BodyHandlers.ofString());
                                    code=readback.statusCode();
                                    retryHeader=readback.headers().firstValue("Retry-After").orElse(null);
                                    if(code==200) {
                                        JsonNode confirmed=json.readTree(readback.body());
                                        if(!matchesTicketPage(confirmed,match.group(1),ticket.id())
                                                || mirrorStatusType(confirmed)==null) code=409;
                                        else if(!matchesProjection(confirmed,json.readTree(payload))) code=503;
                                    }
                                }
                            }
                        }
                    }
                }
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt(); return;
            } catch(java.io.IOException unavailable) { code=503; }
            if(code==429) {
                jdbc.sql("UPDATE trading_delivery_notion_control SET retry_after=GREATEST(retry_after,:at) WHERE id=1")
                    .param("at",java.sql.Timestamp.from(retryAt(retryHeader,clock.instant()))).update();
            }
            String status=code==200?"SYNCED":(code==400||code==401||code==403||code==404||code==409?"BLOCKED":"RETRY");
            jdbc.sql("""
                INSERT INTO trading_delivery_notion_sync(ticket_id,projection_hash,last_attempt_at,last_success_at,status)
                VALUES(:ticket,:hash,:now,CASE WHEN :status='SYNCED' THEN CAST(:now AS timestamptz) ELSE NULL END,:status)
                ON CONFLICT(ticket_id) DO UPDATE SET
                    projection_hash=EXCLUDED.projection_hash,last_attempt_at=EXCLUDED.last_attempt_at,
                    last_success_at=COALESCE(EXCLUDED.last_success_at,trading_delivery_notion_sync.last_success_at),
                    status=EXCLUDED.status
                """).param("ticket",ticket.id()).param("hash",hash)
                .param("now",java.sql.Timestamp.from(now)).param("status",status).update();
            if(++attempted>=4 || code==429 || code==401 || code==403) return;
        }
    }

    /**
     * Version change invalidates all previous write-acknowledgement-only rows.
     * Every current SYNCED v6 projection is backed by an exact successful GET.
     */
    static String projectionHash(TradingDeliveryProgressService.Ticket ticket) {
        var match=PAGE.matcher(ticket.notionUrl());
        if(ticket.receipt()==null || !match.matches()) return null;
        String value="identity-v6-readback|"+match.group(1)+"|"+ticket.implementationCompleted()
            +"|"+ticket.status()+"|"+ticket.blocker()+"|"+ticket.definitionVersion()+"|"+ticket.receipt().sequence();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable",impossible);
        }
    }

    /** Bounded provider backoff; never busy-loop on malformed or past headers. */
    static Instant retryAt(String header,Instant now) {
        long seconds=300;
        if(header!=null) {
            try { seconds=Long.parseLong(header.trim()); }
            catch(NumberFormatException notSeconds) {
                try { seconds=Duration.between(now,ZonedDateTime.parse(header.trim(),
                    DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds(); }
                catch(java.time.DateTimeException invalid) { seconds=300; }
            }
        }
        if(seconds<=0) seconds=300;
        return now.plusSeconds(Math.min(seconds,86400));
    }

    private HttpRequest.Builder pageRequest(URI page) {
        return HttpRequest.newBuilder(page).timeout(Duration.ofSeconds(12))
            .header("Authorization","Bearer "+token).header("Notion-Version","2026-03-11");
    }

    static boolean matchesTicketPage(JsonNode page,String pageId,String ticketId) {
        if(page==null || !"page".equals(page.path("object").asText())
                || !pageId.equals(page.path("id").asText().replace("-",""))) return false;
        JsonNode archived=page.path("archived");
        JsonNode inTrash=page.path("in_trash");
        // Notion's current API omits the deprecated archived field and returns
        // in_trash=false. Older responses may still provide archived instead.
        boolean active;
        if(archived.isBoolean()) {
            active=!archived.asBoolean() && (!inTrash.isBoolean() || !inTrash.asBoolean());
        } else {
            active=(archived.isMissingNode() || archived.isNull())
                && inTrash.isBoolean() && !inTrash.asBoolean();
        }
        if(!active) return false;
        JsonNode property=page.path("properties").path("Ticket");
        JsonNode parts=property.path("rich_text");
        if(!"rich_text".equals(property.path("type").asText()) || !parts.isArray() || parts.isEmpty())
            return false;
        StringBuilder value=new StringBuilder();
        for(JsonNode part:parts) {
            if(!"text".equals(part.path("type").asText()) || !part.path("plain_text").isTextual()) return false;
            value.append(part.path("plain_text").asText());
        }
        return ticketId.equals(value.toString());
    }

    /** Only the expected writable schema may be used. Both Notion board styles are supported. */
    static String mirrorStatusType(JsonNode page) {
        JsonNode properties=page.path("properties");
        JsonNode status=properties.path("Status");
        String type=status.path("type").asText();
        JsonNode evidence=properties.path("Evidence");
        if(!java.util.Set.of("status","select").contains(type)
                || !(status.path(type).isObject() || status.path(type).isNull())
                || !"rich_text".equals(evidence.path("type").asText())
                || !evidence.path("rich_text").isArray()) return null;
        return type;
    }

    /** Compare only the two properties owned by the one-way mirror. A current page
     * needs no PATCH, while drift is repaired exclusively from the canonical receipt. */
    static boolean matchesProjection(JsonNode remote,JsonNode desired) {
        JsonNode actual=remote.path("properties");
        JsonNode expected=desired.path("properties");
        JsonNode status=actual.path("Status");
        String type=mirrorStatusType(remote);
        if(type==null || !expected.path("Status").path(type).path("name").isTextual()
                || !expected.path("Status").path(type).path("name").asText()
                    .equals(status.path(type).path("name").asText())) return false;
        JsonNode evidence=actual.path("Evidence");
        JsonNode parts=evidence.path("rich_text");
        if(!"rich_text".equals(evidence.path("type").asText()) || !parts.isArray() || parts.isEmpty())
            return false;
        StringBuilder value=new StringBuilder();
        for(JsonNode part:parts) {
            if(!"text".equals(part.path("type").asText()) || !part.path("plain_text").isTextual()) return false;
            value.append(part.path("plain_text").asText());
        }
        return expected.at("/Evidence/rich_text/0/text/content").asText().equals(value.toString());
    }

    static Map<String,Object> projection(TradingDeliveryProgressService.Ticket ticket) {
        return projection(ticket,"status");
    }

    static Map<String,Object> projection(TradingDeliveryProgressService.Ticket ticket,String type) {
        if(!java.util.Set.of("status","select").contains(type))
            throw new IllegalArgumentException("Unsupported mirror status property");
        var receipt=ticket.receipt();
        if(receipt==null) throw new IllegalArgumentException("No recorded receipt");
        String status=switch(ticket.status()) {
            case "VERIFIED" -> "Verified";
            case "BLOCKED" -> "Blocked";
            case "REVIEW" -> "Review";
            case "IN_PROGRESS" -> "In progress";
            default -> "Backlog";
        };
        String evidence="DB receipt "+receipt.sequence()+" | "+receipt.receiptKind()+" | "
            +receipt.evidenceRef()+" | "+receipt.revision()+" | "+receipt.observedAt()
            +" | "+(ticket.blocker()==null?receipt.reasonCode():ticket.blocker())
            +(ticket.implementationCompleted()?" | Implementation completed; formal status: "+status:"");
        // Exactly two database properties, never page content, credentials, market data or account details.
        return Map.of("properties",Map.of("Status",Map.of(type,Map.of("name",status)),
            "Evidence",Map.of("rich_text",java.util.List.of(Map.of("type","text",
                "text",Map.of("content",evidence))))));
    }
}
