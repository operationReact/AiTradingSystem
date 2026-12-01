package in.aitradingsystem.delivery;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** First source-backed progress receipt only. Never changes any existing human decision,
 * never accepts a ticket. Shared scans exclude private datasets; the internal
 * owner adapter supplies only the configured owner's opaque source references. */
@Service
public class TradingDeliverySourceReceiptService {
    private final JdbcClient jdbc;
    private final TradingDeliveryProgressService progress;
    private record Source(UUID id, Instant at, String ref) {}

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
            SELECT r.id,r.completed_at FROM candle_backfill_run r
             WHERE r.exchange='NSE' AND r.interval='ONE_DAY' AND r.status='SUCCEEDED'
               AND r.completed_at IS NOT NULL AND r.completed_at<=clock_timestamp() AND r.persisted_rows>0
               AND EXISTS (SELECT 1 FROM candle_backfill_checkpoint c WHERE c.run_id=r.id
                           AND c.status='SUCCEEDED' AND c.persisted_rows>0)
               AND EXISTS (SELECT 1 FROM market_candle m WHERE m.exchange=r.exchange
                           AND m.symbol_token=r.symbol_token AND m.interval=r.interval
                           AND m.candle_time >= (r.from_date::timestamp AT TIME ZONE 'Asia/Kolkata')
                           AND m.candle_time < ((r.to_date+1)::timestamp AT TIME ZONE 'Asia/Kolkata'))
             ORDER BY r.completed_at DESC,r.id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),
                "RUN:"+rs.getObject(1,UUID.class))).optional();
        if(daily.isPresent())
            emitted+=first("SW-01",daily.get(),observerRevision,"AUTO_SHARED_DAILY_BACKFILL_OBSERVED");
        var replay=jdbc.sql("""
            SELECT r.id,r.created_at FROM paper_backtest_run r
             WHERE r.data_source='MARKET_CANDLE' AND r.interval<>'ONE_DAY'
               AND r.status='SUCCEEDED' AND r.square_off_time IS NOT NULL
               AND r.candles_evaluated>0 AND r.source_candle_count>0 AND r.data_cutoff_at IS NOT NULL
               AND r.created_at<=clock_timestamp()
             ORDER BY r.created_at DESC,r.id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),
                "RUN:"+rs.getObject(1,UUID.class))).optional();
        if(replay.isPresent())
            emitted+=first("P02-05",replay.get(),observerRevision,"AUTO_INTRADAY_REPLAY_OBSERVED");
        // A daily-interval replay is engineering evidence, not a swing-holding
        // backtest certification (the engine may still square off daily).
        var dailyReplay=jdbc.sql("""
            SELECT id,created_at FROM paper_backtest_run
            WHERE data_source='MARKET_CANDLE' AND interval='ONE_DAY' AND status='SUCCEEDED'
              AND candles_evaluated>0 AND source_candle_count>0 AND data_cutoff_at IS NOT NULL
              AND created_at<=clock_timestamp()
            ORDER BY created_at DESC,id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),
                "RUN:"+rs.getObject(1,UUID.class))).optional();
        if(dailyReplay.isPresent())
            emitted+=first("SW-02",dailyReplay.get(),observerRevision,"AUTO_DAILY_INTERVAL_REPLAY_OBSERVED");
        // Require an actual matching verified checkpoint and immutable manifest,
        // not an aggregate coverage count or a standalone quality assertion.
        var dataset=jdbc.sql("""
            SELECT c.coverage_id,c.recorded_at,c.dataset_digest
            FROM golden_source_coverage_evidence c
            JOIN golden_data_provider p ON p.provider_id=c.provider_id
            WHERE p.source_kind='EXTERNAL' AND c.quality_status='VERIFIED' AND c.expected_records>0
              AND c.valid_records=c.expected_records AND c.recorded_at<=clock_timestamp()
              AND EXISTS (
                SELECT 1 FROM golden_dataset_backfill_chunk b
                JOIN golden_dataset_backfill_job j ON j.job_id=b.job_id
                JOIN golden_dataset_object_manifest m ON m.chunk_id=b.chunk_id
                WHERE b.status='VERIFIED' AND b.dataset_digest=c.dataset_digest
                  AND b.source_evidence_digest=c.source_evidence_digest
                  AND b.expected_records=c.expected_records AND b.valid_records=c.valid_records
                  AND b.from_date=c.from_date AND b.through_date=c.through_date
                  AND j.provider_id=c.provider_id AND j.source_domain=c.source_domain
                  AND j.listing_id::text=c.scope_id AND j.interval_name=c.interval_name
                  AND m.published_at<=clock_timestamp())
            ORDER BY c.recorded_at DESC,c.coverage_id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),
                "DATASET:"+rs.getString(3))).optional();
        if(dataset.isPresent())
            emitted+=first("P01-04",dataset.get(),observerRevision,"AUTO_DATASET_CUSTODY_OBSERVED");
        // A completed orchestration job is lifecycle evidence, not an economic PASS.
        // Shared receipts must never expose IDs from the unscoped owner-private job ledger.
        var certificationJob=jdbc.sql("""
            SELECT j.id,j.updated_at FROM intraday_certification_job j
             WHERE j.dataset='MARKET_CANDLE' AND j.interval<>'ONE_DAY'
               AND j.status='COMPLETED' AND j.updated_at>=j.created_at
               AND j.updated_at<=clock_timestamp()
               AND EXISTS (SELECT 1 FROM intraday_certification_job_item i
                           WHERE i.job_id=j.id AND i.attempts>0)
               AND NOT EXISTS (SELECT 1 FROM intraday_certification_job_item i
                               WHERE i.job_id=j.id AND
                                 (i.status NOT IN ('DONE','BLOCKED','FAILED')
                                  OR i.updated_at>j.updated_at OR i.updated_at<j.created_at))
             ORDER BY j.updated_at DESC,j.id LIMIT 1
            """).query((rs,n)->new Source(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),
                "RUN:"+rs.getObject(1,UUID.class))).optional();
        if(certificationJob.isPresent())
            emitted+=first("P02-03",certificationJob.get(),observerRevision,
                "AUTO_SHARED_CERTIFICATION_JOB_OBSERVED",null,"shared-certification-job-v1");
        // The adapter's own first persisted source is evidence of integration
        // activity only. It cannot review or accept SH-04.
        Source integration=daily.orElse(replay.orElse(dailyReplay.orElse(dataset.orElse(null))));
        if(integration!=null)
            emitted+=first("SH-04",integration,observerRevision,"AUTO_SOURCE_INTEGRATION_OBSERVED");
        return emitted;
    }

    private int first(String ticketId, Source source, String revision, String reason) {
        return first(ticketId,source,revision,reason,null,"shared-source-v2");
    }

    /** Internal owner adapter only; caller holds the delivery write lock in its transaction. */
    int ownerSource(String ticketId,UUID sourceId,Instant at,String observerRevision,
            String producerRevision,String adapter,String reason) {
        return first(ticketId,new Source(sourceId,at,"RUN:"+sourceId),observerRevision,reason,producerRevision,adapter);
    }

    int externalSource(String ticketId,UUID sourceId,Instant at,String ref,String revision,String adapter,String reason) {
        return first(ticketId,new Source(sourceId,at,ref),revision,reason,revision,adapter);
    }

    private int first(String ticketId, Source source, String revision, String reason,
            String sourceRevision,String adapter) {
        var ticket=progress.snapshot().tickets().stream().filter(t->ticketId.equals(t.id())).findFirst()
            .orElseThrow();
        // An explicit REOPENED receipt also takes priority over this worker.
        if(ticket.receipt()!=null) return 0;
        UUID key=UUID.nameUUIDFromBytes(("delivery-source-v1:"+ticketId+":"+source.id()).getBytes(StandardCharsets.UTF_8));
        var receipt=progress.record(ticketId,new TradingDeliveryProgressService.Request(key,0,ticket.definitionVersion(),
            "IN_PROGRESS","DATA",source.ref(),revision,reason));
        jdbc.sql("""
            INSERT INTO trading_delivery_source_provenance(receipt_sequence,adapter_version,source_id,source_recorded_at,source_revision)
            VALUES(:receipt,:adapter,:source,:at,:revision)
            """).param("receipt",receipt.sequence()).param("source",source.id())
            .param("adapter",adapter).param("revision",sourceRevision,java.sql.Types.VARCHAR)
            .param("at",java.sql.Timestamp.from(source.at())).update();
        return 1;
    }
}
