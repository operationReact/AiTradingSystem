package in.aitradingsystem.delivery;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read-only per-ticket parity against the current canonical snapshot.
 * A previously SYNCED row, stale readback or old projection hash cannot count.
 * No remote status is imported and no REVIEW/VERIFIED receipt is generated.
 */
@Service
public class TradingDeliveryNotionProjectionAudit {
    private final TradingDeliveryProgressService progress;
    private final JdbcClient jdbc;
    public TradingDeliveryNotionProjectionAudit(TradingDeliveryProgressService progress, JdbcClient jdbc) {
        this.progress=progress;this.jdbc=jdbc;
    }
    public record Summary(long expected,long matched) {}
    private record Readback(String hash,String status,Instant successAt) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Summary inspect(Instant now) {
        Objects.requireNonNull(now);
        var tickets=progress.snapshot().tickets();
        Map<String,Readback> checks=new HashMap<>();
        jdbc.sql("SELECT ticket_id,projection_hash,status,last_success_at FROM trading_delivery_notion_sync")
            .query((rs,n)->{
                var at=rs.getTimestamp(4);
                return Map.entry(rs.getString(1),new Readback(rs.getString(2),rs.getString(3),
                    at==null?null:at.toInstant()));
            }).list().forEach(entry->checks.put(entry.getKey(),entry.getValue()));
        long expected=0,matched=0;
        for(var ticket:tickets) {
            if(ticket.receipt()==null) continue;
            expected++;
            String hash=TradingDeliveryNotionSyncWorker.projectionHash(ticket);
            var row=checks.get(ticket.id());
            if(hash!=null && row!=null && "SYNCED".equals(row.status()) && hash.equals(row.hash())
                    && row.successAt()!=null && !row.successAt().isAfter(now)
                    && row.successAt().isAfter(now.minus(TradingDeliveryNotionSyncWorker.RECONCILE_INTERVAL))) matched++;
        }
        return new Summary(expected,matched);
    }
}
