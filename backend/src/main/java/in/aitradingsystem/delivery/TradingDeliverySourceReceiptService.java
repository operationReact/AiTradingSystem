package in.aitradingsystem.delivery;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** First source-backed progress receipt only. Never changes any existing human decision,
 * never accepts a ticket, and never reads owner-private run identifiers. */
@Service
public class TradingDeliverySourceReceiptService {
    private final JdbcClient jdbc;
    private final TradingDeliveryProgressService progress;

    public TradingDeliverySourceReceiptService(JdbcClient jdbc, TradingDeliveryProgressService progress) {
        this.jdbc=jdbc;
        this.progress=progress;
    }

    @Transactional
    public int capture(String observerRevision) {
        if(observerRevision==null || !observerRevision.matches("[0-9a-f]{40}")) return 0;
        // Serialize with the ordinary operator receipt path, including the no-receipt check.
        jdbc.sql("SELECT id FROM trading_delivery_write_lock WHERE id=1 FOR UPDATE").query(Integer.class).single();
        int emitted=0;
        var daily=jdbc.sql("""
            SELECT r.id FROM candle_backfill_run r
             WHERE r.exchange='NSE' AND r.interval='ONE_DAY' AND r.status='SUCCEEDED'
               AND r.completed_at IS NOT NULL AND r.persisted_rows>0
               AND EXISTS (SELECT 1 FROM candle_backfill_checkpoint c WHERE c.run_id=r.id
                           AND c.status='SUCCEEDED' AND c.persisted_rows>0)
               AND EXISTS (SELECT 1 FROM market_candle m WHERE m.exchange=r.exchange
                           AND m.symbol_token=r.symbol_token AND m.interval=r.interval
                           AND m.candle_time >= (r.from_date::timestamp AT TIME ZONE 'Asia/Kolkata')
                           AND m.candle_time < ((r.to_date+1)::timestamp AT TIME ZONE 'Asia/Kolkata'))
             ORDER BY r.completed_at DESC,r.id LIMIT 1
            """).query(UUID.class).optional();
        if(daily.isPresent())
            emitted+=first("SW-01",daily.get(),observerRevision,"AUTO_SHARED_DAILY_BACKFILL_OBSERVED");
        var replay=jdbc.sql("""
            SELECT r.id FROM paper_backtest_run r
             WHERE r.data_source='MARKET_CANDLE' AND r.interval<>'ONE_DAY'
               AND r.status='SUCCEEDED' AND r.square_off_time IS NOT NULL
               AND r.candles_evaluated>0 AND r.source_candle_count>0 AND r.data_cutoff_at IS NOT NULL
             ORDER BY r.created_at DESC,r.id LIMIT 1
            """).query(UUID.class).optional();
        if(replay.isPresent())
            emitted+=first("P02-05",replay.get(),observerRevision,"AUTO_INTRADAY_REPLAY_OBSERVED");
        return emitted;
    }

    private int first(String ticketId, UUID run, String revision, String reason) {
        var ticket=progress.snapshot().tickets().stream().filter(t->ticketId.equals(t.id())).findFirst()
            .orElseThrow();
        // An explicit REOPENED receipt also takes priority over this worker.
        if(ticket.receipt()!=null) return 0;
        UUID key=UUID.nameUUIDFromBytes(("delivery-source-v1:"+ticketId+":"+run).getBytes(StandardCharsets.UTF_8));
        progress.record(ticketId,new TradingDeliveryProgressService.Request(key,0,ticket.definitionVersion(),
            "IN_PROGRESS","DATA","RUN:"+run,revision,reason));
        return 1;
    }
}
