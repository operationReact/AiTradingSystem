package in.aitradingsystem.certification;

import in.aitradingsystem.backtest.BacktestException;
import in.aitradingsystem.backtest.PaperBacktestRequest;
import in.aitradingsystem.backtest.PaperBacktestService;
import in.aitradingsystem.backtest.WalkForwardRequest;
import in.aitradingsystem.backtest.WalkForwardValidationService;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * P02-03 certification-job orchestrator. Resumable, idempotent certification jobs that evaluate
 * registered strategies over a chosen dataset by REUSING {@link PaperBacktestService} and
 * {@link WalkForwardValidationService} — never a duplicate engine — and write dispositions into the
 * P02-06 eligibility registry. The 60-session coverage gate is enforced from actual owner-private
 * coverage, not a hardcoded assumption. No trading authority; no real orders.
 */
@Service
public class CertificationJobService {
    private static final Logger LOG = LoggerFactory.getLogger(CertificationJobService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_ATTEMPTS = 3;
    private static final int ITEMS_PER_INVOCATION = 50;
    private static final BigDecimal CAPITAL = new BigDecimal("100000");

    private final JdbcClient jdbc;
    private final PaperBacktestService backtests;
    private final WalkForwardValidationService walkForward;
    private final IntradayStrategyEligibilityRepository eligibility;
    private final in.aitradingsystem.marketdata.IntradayCoverageService coverage;
    private final InstrumentMasterService instruments;
    private final String ownerSubject;

    public CertificationJobService(JdbcClient jdbc, PaperBacktestService backtests,
            WalkForwardValidationService walkForward, IntradayStrategyEligibilityRepository eligibility,
            in.aitradingsystem.marketdata.IntradayCoverageService coverage,
            InstrumentMasterService instruments,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.jdbc = jdbc;
        this.backtests = backtests;
        this.walkForward = walkForward;
        this.eligibility = eligibility;
        this.coverage = coverage;
        this.instruments = instruments;
        this.ownerSubject = ownerSubject;
    }

    public record StrategyRef(String strategyId, String strategyCode) {}
    public record JobItemView(String strategyId, String strategyCode, String status, int attempts,
            String evaluationStatus, String backtestResult, String oosResult, String certificationStatus,
            Integer eligibleSessions, String failureCode) {}
    public record JobView(UUID id, String status, String dataset, String interval, long instrumentId,
            LocalDate from, LocalDate through, String policyVersion, List<JobItemView> items) {}

    /** Internal lookup for resuming a bounded, previously created research pilot. */
    java.util.Optional<UUID> findJobByIdempotencyKey(String key) {
        return jdbc.sql("SELECT id FROM intraday_certification_job WHERE idempotency_key=:k")
            .param("k", key).query(UUID.class).optional();
    }

    /** Idempotent create: a repeat idempotencyKey returns the existing job id without duplicating work. */
    @Transactional
    public UUID createJob(String idempotencyKey, String policyVersion, String dataset, String interval,
            long instrumentId, LocalDate from, LocalDate through, int maxConcurrency,
            List<StrategyRef> strategies) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey is required");
        }
        var existing = jdbc.sql("SELECT id FROM intraday_certification_job WHERE idempotency_key=:k")
            .param("k", idempotencyKey).query(UUID.class).optional();
        if (existing.isPresent()) return existing.get();

        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO intraday_certification_job
                  (id,idempotency_key,policy_version,dataset,interval,instrument_id,date_from,date_through,max_concurrency,status)
                VALUES (:id,:k,:pol,:ds,:iv,:inst,:from,:through,:conc,'PENDING')
                """)
            .param("id", id).param("k", idempotencyKey).param("pol", policyVersion)
            .param("ds", dataset).param("iv", interval).param("inst", instrumentId)
            .param("from", from).param("through", through)
            .param("conc", Math.max(1, Math.min(8, maxConcurrency))).update();
        for (StrategyRef s : strategies) {
            jdbc.sql("""
                    INSERT INTO intraday_certification_job_item (job_id,strategy_id,strategy_code,status)
                    VALUES (:job,:sid,:code,'PENDING') ON CONFLICT DO NOTHING
                    """).param("job", id).param("sid", s.strategyId()).param("code", s.strategyCode())
                .update();
        }
        return id;
    }

    /**
     * Process pending items of a job (resumable; safe to call repeatedly). Each item is evaluated once
     * per call; transient failures are retried up to {@link #MAX_ATTEMPTS}. Returns processed count.
     */
    public int processPending(UUID jobId) {
        var job = jdbc.sql("SELECT status,dataset,interval,instrument_id,date_from,date_through,policy_version "
                + "FROM intraday_certification_job WHERE id=:id")
            .param("id", jobId).query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getLong(4), rs.getObject(5, LocalDate.class),
                rs.getObject(6, LocalDate.class), rs.getString(7)}).optional().orElse(null);
        if (job == null || "CANCELLED".equals(job[0]) || "COMPLETED".equals(job[0])) return 0;
        jdbc.sql("UPDATE intraday_certification_job SET status='RUNNING',updated_at=clock_timestamp() WHERE id=:id AND status='PENDING'")
            .param("id", jobId).update();

        var pending = jdbc.sql("""
                SELECT strategy_id,strategy_code,attempts FROM intraday_certification_job_item
                 WHERE job_id=:id AND status IN ('PENDING','RUNNING') AND attempts < :max
                 ORDER BY strategy_id LIMIT :lim
                """).param("id", jobId).param("max", MAX_ATTEMPTS).param("lim", ITEMS_PER_INVOCATION)
            .query((rs, n) -> new String[]{rs.getString(1), rs.getString(2), String.valueOf(rs.getInt(3))})
            .list();

        int processed = 0;
        for (String[] item : pending) {
            evaluateItem(jobId, item[0], item[1],
                (String) job[1], (String) job[2], (long) job[3],
                (LocalDate) job[4], (LocalDate) job[5], (String) job[6]);
            processed++;
        }
        // Complete the job when nothing remains actionable.
        long remaining = jdbc.sql("SELECT count(*) FROM intraday_certification_job_item WHERE job_id=:id AND status IN ('PENDING','RUNNING') AND attempts < :max")
            .param("id", jobId).param("max", MAX_ATTEMPTS).query(Long.class).single();
        if (remaining == 0) {
            jdbc.sql("UPDATE intraday_certification_job SET status='COMPLETED',updated_at=clock_timestamp() WHERE id=:id AND status='RUNNING'")
                .param("id", jobId).update();
        }
        return processed;
    }

    // Not @Transactional: invoked internally (no proxy) and intentionally resumable — an item left
    // RUNNING by a crash is re-picked on the next processPending call while attempts remain.
    void evaluateItem(UUID jobId, String strategyId, String strategyCode, String dataset,
            String interval, long instrumentId, LocalDate from, LocalDate through, String policyVersion) {
        jdbc.sql("UPDATE intraday_certification_job_item SET status='RUNNING',attempts=attempts+1,updated_at=clock_timestamp() WHERE job_id=:j AND strategy_id=:s")
            .param("j", jobId).param("s", strategyId).update();

        HistoricalCandleInterval hci = HistoricalCandleInterval.valueOf(interval);
        boolean backtestRan = false;
        String backtestCode = null;
        UUID backtestRunId = null;
        String backtestVersion = null;
        try {
            var detail = backtests.run(new PaperBacktestRequest(instrumentId, hci, from, through,
                    CAPITAL, strategyCode, dataset));
            backtestRunId = detail.run().id();
            var evidence=backtests.evidence(backtestRunId).orElseThrow(()->
                new BacktestException("BACKTEST_EVIDENCE_MISSING","Persisted evaluation evidence is missing"));
            String expectedSource=in.aitradingsystem.backtest.OwnerPrivateCandleDataset.isOwnerDataset(dataset)
                ?in.aitradingsystem.backtest.OwnerPrivateCandleDataset.SOURCE_OWNER_PRIVATE:"MARKET_CANDLE";
            if(!strategyCode.equals(evidence.strategyCode()) || !expectedSource.equals(evidence.dataSource())
                    || !hci.name().equals(evidence.interval()) || !from.equals(evidence.fromDate())
                    || !through.equals(evidence.toDate()) || detail.run().instrumentId()!=instrumentId
                    || detail.run().candlesEvaluated()<=0 || evidence.strategyVersion()==null
                    || evidence.strategyVersion().isBlank() || !evidence.strategyVersion().equals(detail.run().strategyVersion()))
                throw new BacktestException("BACKTEST_EVIDENCE_MISMATCH","Persisted evaluation identity does not match");
            backtestVersion=evidence.strategyVersion();
            backtestRan = true;
        } catch (BacktestException e) {
            backtestCode = e.code();
        } catch (RuntimeException e) {
            backtestCode = "BACKTEST_ERROR";
        }

        int sessions = backtestRan ? eligibleSessions(instrumentId, hci, from, through) : 0;
        boolean oosRan = false;
        String oosCode = null;
        UUID walkforwardRunId = null;
        if (backtestRan && sessions >= PaperBacktestService.CERTIFICATION_MIN_SESSIONS) {
            try {
                var detail=walkForward.runForCertification(
                    new WalkForwardRequest(instrumentId,hci,from,through,40,10,10,CAPITAL),
                    strategyCode,dataset,backtestVersion);
                var run=detail.run();
                if(!"SUCCEEDED".equals(run.status()) || run.completedAt()==null || detail.folds().isEmpty()
                        || !strategyCode.equals(run.strategyCode()) || !backtestVersion.equals(run.strategyVersion())
                        || run.instrumentId()!=instrumentId || !hci.name().equals(run.interval())
                        || !from.equals(run.fromDate()) || !through.equals(run.toDate()))
                    throw new BacktestException("OOS_EVIDENCE_MISMATCH","Walk-forward result is incomplete or mismatched");
                walkforwardRunId=run.id();
                oosRan = true;
            } catch (BacktestException e) {
                oosCode = e.code();
            } catch (RuntimeException e) {
                oosCode = "OOS_ERROR";
            }
        }

        var outcome = CertificationOutcomeMapper.evaluate(backtestRan, backtestCode, sessions, oosRan,
                oosCode, PaperBacktestService.CERTIFICATION_MIN_SESSIONS);
        // Item is DONE when the evaluation completed (regardless of certification state); FAILED/blocked
        // evaluations mark the item BLOCKED. Certification remains a separate decision.
        String itemStatus = "COMPLETED".equals(outcome.evaluationStatus()) ? "DONE" : "BLOCKED";
        jdbc.sql("""
                UPDATE intraday_certification_job_item SET status=:st,evaluation_status=:ev,
                   backtest_result=:bt,oos_result=:oos,certification_status=:cs,eligible_sessions=:sess,
                   failure_code=:fc,backtest_run_id=:brid,walkforward_run_id=:wfid,updated_at=clock_timestamp()
                 WHERE job_id=:j AND strategy_id=:s
                """).param("st", itemStatus).param("ev", outcome.evaluationStatus())
            .param("bt", outcome.backtestResult()).param("oos", outcome.oosResult())
            .param("cs", outcome.certificationStatus()).param("sess", sessions)
            .param("fc", outcome.failureCode()).param("brid", backtestRunId, java.sql.Types.OTHER)
            .param("wfid",walkforwardRunId,java.sql.Types.OTHER)
            .param("j", jobId).param("s", strategyId).update();

        try {
            // Records the EVALUATION outcome only. Never certifies and never sets readiness.
            var refs=new java.util.ArrayList<String>();
            if(backtestRan) refs.add("backtest:"+backtestRunId);
            if(oosRan) refs.add("walkforward:"+walkforwardRunId);
            eligibility.recordEvaluationOutcome(strategyId, outcome.evaluationStatus(),
                outcome.certificationStatus(), outcome.backtestResult(), outcome.oosResult(),
                policyVersion, outcome.failureCode() == null ? "" : outcome.failureCode(),
                refs);
        } catch (RuntimeException e) {
            // The refusal is recorded with its specific reason (never silently dropped, never a generic
            // label): a missing registry row, or an attempt to overwrite an approved CERTIFIED decision.
            String code = e.getMessage() != null && e.getMessage().matches("[A-Z_]{1,80}")
                    ? e.getMessage() : "ELIGIBILITY_WRITE_FAILED";
            LOG.warn("Eligibility update refused for {}: {}", strategyId, code);
            jdbc.sql("UPDATE intraday_certification_job_item SET failure_code=:c WHERE job_id=:j AND strategy_id=:s")
                .param("c", code).param("j", jobId).param("s", strategyId).update();
        }
    }

    /**
     * Eligible (complete) owner-private sessions, delegated to the shared coverage ledger
     * ({@link in.aitradingsystem.marketdata.IntradayCoverageService#eligibleSessions}) so the
     * certification gate and the dashboard use one definition — holidays, special sessions, boundaries
     * and partial-session exclusion are all handled there. No parallel calculation here.
     */
    private int eligibleSessions(long instrumentId, HistoricalCandleInterval interval,
            LocalDate from, LocalDate through) {
        Instrument instrument;
        try {
            instrument = instruments.requireActiveInstrument(instrumentId);
        } catch (RuntimeException e) {
            return 0;
        }
        return coverage.eligibleSessions(ownerSubject, instrument.symbolToken(), interval.name(), from, through);
    }

    @Transactional
    public void cancel(UUID jobId) {
        jdbc.sql("UPDATE intraday_certification_job_item SET status='CANCELLED',updated_at=clock_timestamp() WHERE job_id=:id AND status IN ('PENDING','RUNNING')")
            .param("id", jobId).update();
        jdbc.sql("UPDATE intraday_certification_job SET status='CANCELLED',updated_at=clock_timestamp() WHERE id=:id AND status IN ('PENDING','RUNNING')")
            .param("id", jobId).update();
    }

    public JobView getJob(UUID jobId) {
        var job = jdbc.sql("SELECT id,status,dataset,interval,instrument_id,date_from,date_through,policy_version FROM intraday_certification_job WHERE id=:id")
            .param("id", jobId)
            .query((rs, n) -> new JobView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getLong(5), rs.getObject(6, LocalDate.class),
                rs.getObject(7, LocalDate.class), rs.getString(8), List.of()))
            .optional().orElse(null);
        if (job == null) return null;
        var items = jdbc.sql("""
                SELECT strategy_id,strategy_code,status,attempts,evaluation_status,backtest_result,
                       oos_result,certification_status,eligible_sessions,failure_code
                  FROM intraday_certification_job_item WHERE job_id=:id ORDER BY strategy_id
                """).param("id", jobId)
            .query((rs, n) -> new JobItemView(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getInt(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                (Integer) rs.getObject(9), rs.getString(10))).list();
        return new JobView(job.id(), job.status(), job.dataset(), job.interval(), job.instrumentId(),
            job.from(), job.through(), job.policyVersion(), items);
    }
}
