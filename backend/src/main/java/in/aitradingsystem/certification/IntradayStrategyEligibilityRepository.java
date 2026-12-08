package in.aitradingsystem.certification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Durable access to the P02-06 eligibility registry. No trading authority; reads/writes rows only. */
@Repository
public class IntradayStrategyEligibilityRepository {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public IntradayStrategyEligibilityRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Insert or update only the seeded definition columns; never touches evaluation or certification. */
    public void upsertDefinition(String strategyId, String name, String family, String assetClass,
            List<String> horizons, boolean inScope, String classification, String implementationStatus,
            String dataRequirements, String dataReadiness) {
        jdbc.sql("""
                INSERT INTO intraday_strategy_eligibility
                  (strategy_id,name,family,asset_class,trading_horizons,intraday_in_scope,
                   intraday_classification,implementation_status,data_requirements,data_readiness)
                VALUES (:id,:name,:family,:asset,:horizons,:scope,:cls,:impl,:req,:ready)
                ON CONFLICT (strategy_id) DO UPDATE SET
                   name=EXCLUDED.name, family=EXCLUDED.family, asset_class=EXCLUDED.asset_class,
                   trading_horizons=EXCLUDED.trading_horizons, intraday_in_scope=EXCLUDED.intraday_in_scope,
                   intraday_classification=EXCLUDED.intraday_classification,
                   implementation_status=EXCLUDED.implementation_status,
                   data_requirements=EXCLUDED.data_requirements, data_readiness=EXCLUDED.data_readiness,
                   updated_at=clock_timestamp()
                """)
            .param("id", strategyId).param("name", name).param("family", family)
            .param("asset", assetClass).param("horizons", String.join(",", horizons))
            .param("scope", inScope).param("cls", classification).param("impl", implementationStatus)
            .param("req", dataRequirements).param("ready", dataReadiness)
            .update();
    }

    /**
     * Record an EVALUATION outcome from the orchestrator. This never certifies and never sets readiness:
     * it writes the evaluation state, the evaluation facts and a non-CERTIFIED certification state
     * (e.g. POLICY_PENDING / EVIDENCE_INSUFFICIENT / DATA_BLOCKED). Certification is a separate decision.
     */
    public void recordEvaluationOutcome(String strategyId, String evaluationStatus,
            String certificationStatus, String backtestResult, String oosResult, String policyVersion,
            String blockingReasons, List<String> evidenceRefs) {
        if ("CERTIFIED".equals(certificationStatus)) {
            throw new IllegalArgumentException("Evaluation cannot set CERTIFIED; use recordCertificationDecision");
        }
        int changed = jdbc.sql("""
                UPDATE intraday_strategy_eligibility SET
                   evaluation_status=:ev, certification_status=:cs, certification_policy_version=:pol,
                   backtest_result=:bt, oos_result=:oos, blocking_reasons=:block, evidence_refs=:evi,
                   evaluated_at=clock_timestamp(), updated_at=clock_timestamp()
                 WHERE strategy_id=:id AND certification_status <> 'CERTIFIED'
                """)
            .param("ev", evaluationStatus).param("cs", certificationStatus).param("pol", policyVersion)
            .param("bt", backtestResult).param("oos", oosResult)
            .param("block", blockingReasons == null ? "" : blockingReasons)
            .param("evi", toJson(evidenceRefs)).param("id", strategyId)
            .update();
        if (changed != 1) {
            // Evaluation never overwrites a CERTIFIED decision: that evidence was approved, and a new
            // evaluation must go through RECERTIFICATION_REQUIRED by an operator instead.
            boolean exists = jdbc.sql("SELECT count(*) FROM intraday_strategy_eligibility WHERE strategy_id=:id")
                .param("id", strategyId).query(Long.class).single() > 0;
            throw new IllegalStateException(exists ? "CERTIFIED_STRATEGY_REQUIRES_RECERTIFICATION"
                : "ELIGIBILITY_ROW_MISSING");
        }
    }

    /**
     * Independently verify both source run references against persisted evaluation records.
     * The certification registry's copied PASS flags are never sufficient by themselves.
     */
    public boolean hasMatchingPersistedCertificationEvidence(
            String strategyId, String policyVersion, List<String> evidenceRefs, int minimumEligibleSessions) {
        if (strategyId == null || policyVersion == null || evidenceRefs == null || evidenceRefs.size() != 2) {
            return false;
        }
        java.util.UUID backtestId = evidenceId(evidenceRefs, "backtest:");
        java.util.UUID walkForwardId = evidenceId(evidenceRefs, "walkforward:");
        if (backtestId == null || walkForwardId == null) return false;

        Boolean matches = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1
                      FROM intraday_strategy_eligibility e
                      JOIN intraday_certification_job_item i ON i.strategy_id=e.strategy_id
                      JOIN intraday_certification_job j ON j.id=i.job_id
                      JOIN paper_backtest_run b ON b.id=i.backtest_run_id
                      JOIN backtest_walk_forward_run w ON w.id=i.walkforward_run_id
                     WHERE e.strategy_id=:strategy
                       AND e.certification_policy_version=:policy
                       AND e.evaluation_status='COMPLETED'
                       AND e.backtest_result='PASS' AND e.oos_result='PASS'
                       AND i.status='DONE' AND i.evaluation_status='COMPLETED'
                       AND i.backtest_result='PASS' AND i.oos_result='PASS'
                       AND i.eligible_sessions >= :minimumSessions
                       AND i.backtest_run_id=:backtest AND i.walkforward_run_id=:walkforward
                       AND j.policy_version=:policy
                       AND j.dataset IN ('MARKET_CANDLE','OWNER_PRIVATE_BROKER')
                       AND b.status='SUCCEEDED' AND b.candles_evaluated > 0
                       AND b.fee_rate >= 0 AND b.slippage_rate >= 0 AND b.total_fees >= 0
                       AND b.strategy_code=i.strategy_code
                       AND b.instrument_id=j.instrument_id AND b.interval=j.interval
                       AND b.from_date=j.date_from AND b.to_date=j.date_through
                       AND b.strategy_version=w.strategy_version
                       AND b.data_source=CASE WHEN j.dataset='OWNER_PRIVATE_BROKER'
                           THEN 'OWNER_PRIVATE_BROKER' ELSE 'MARKET_CANDLE' END
                       AND w.status='SUCCEEDED' AND w.completed_at IS NOT NULL
                       AND w.completed_at >= w.created_at
                       AND w.completed_at <= clock_timestamp()
                       AND w.strategy_code=i.strategy_code
                       AND w.instrument_id=j.instrument_id AND w.interval=j.interval
                       AND w.from_date=j.date_from AND w.to_date=j.date_through
                       AND (w.to_date-w.from_date+1) >= (w.training_window_days+w.validation_window_days)
                       AND (SELECT count(*) FROM backtest_walk_forward_fold f WHERE f.walk_forward_id=w.id)
                           = 1 + ((w.to_date-w.from_date+1-w.training_window_days-w.validation_window_days)/w.step_days)
                       AND NOT EXISTS (
                           SELECT 1
                             FROM backtest_walk_forward_fold f
                             JOIN paper_backtest_run tr ON tr.id=f.training_run_id
                             JOIN paper_backtest_run vr ON vr.id=f.validation_run_id
                            WHERE f.walk_forward_id=w.id
                              AND (tr.instrument_id<>j.instrument_id OR vr.instrument_id<>j.instrument_id
                                OR tr.interval<>j.interval OR vr.interval<>j.interval
                                OR tr.strategy_code<>i.strategy_code OR vr.strategy_code<>i.strategy_code
                                OR tr.strategy_version<>w.strategy_version OR vr.strategy_version<>w.strategy_version
                                OR tr.data_source IS DISTINCT FROM b.data_source
                                OR vr.data_source IS DISTINCT FROM b.data_source
                                OR tr.exchange<>b.exchange OR vr.exchange<>b.exchange
                                OR tr.trading_symbol<>b.trading_symbol OR vr.trading_symbol<>b.trading_symbol
                                OR tr.id=vr.id OR tr.id=b.id OR vr.id=b.id
                                OR f.training_from<>w.from_date+(f.fold_number-1)*w.step_days
                                OR f.training_to<>f.training_from+w.training_window_days-1
                                OR f.validation_from<>f.training_to+1
                                OR f.validation_to<>f.validation_from+w.validation_window_days-1
                                OR f.validation_to>w.to_date
                                OR tr.fee_rate<>b.fee_rate OR vr.fee_rate<>b.fee_rate
                                OR tr.slippage_rate<>b.slippage_rate OR vr.slippage_rate<>b.slippage_rate
                                OR tr.total_fees<0 OR vr.total_fees<0
                                OR tr.from_date<>f.training_from OR tr.to_date<>f.training_to
                                OR vr.from_date<>f.validation_from OR vr.to_date<>f.validation_to
                                OR tr.status<>'SUCCEEDED' OR vr.status<>'SUCCEEDED'
                                OR tr.candles_evaluated<=0 OR vr.candles_evaluated<=0)
                       )
                )
                """)
            .param("strategy", strategyId).param("policy", policyVersion)
            .param("minimumSessions", minimumEligibleSessions)
            .param("backtest", backtestId).param("walkforward", walkForwardId)
            .query(Boolean.class).single();
        return Boolean.TRUE.equals(matches);
    }

    private java.util.UUID evidenceId(List<String> refs, String prefix) {
        java.util.UUID found = null;
        for (String ref : refs) {
            if (ref == null || !ref.startsWith(prefix)) continue;
            if (found != null) return null;
            String value = ref.substring(prefix.length());
            try {
                java.util.UUID parsed = java.util.UUID.fromString(value);
                if (!parsed.toString().equalsIgnoreCase(value)) return null;
                found = parsed;
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return found;
    }

    /** Load the approved-policy state for a version, or empty when no such policy row exists. */
    public Optional<CertificationDecisionGate.Policy> findPolicy(String policyVersion) {
        if (policyVersion == null) return Optional.empty();
        return jdbc.sql("""
                SELECT status, acceptance_thresholds IS NOT NULL AS thresholds, approved_by, max_validity_days
                  FROM intraday_certification_policy WHERE policy_version=:v
                """).param("v", policyVersion)
            .query((rs, n) -> new CertificationDecisionGate.Policy(rs.getString(1), rs.getBoolean(2),
                rs.getString(3), (Integer) rs.getObject(4)))
            .optional();
    }

    /**
     * Apply a gated certification decision to the row. Called only by the service after the pure gate
     * passed, inside the same transaction as {@link #appendAudit}.
     */
    public void applyDecision(String strategyId, String certificationStatus, String policyVersion,
            boolean paperReady, String certifiedBy, java.time.Instant expiresAt, String rationale) {
        int changed = jdbc.sql("""
                UPDATE intraday_strategy_eligibility SET
                   certification_status=:cs, certification_policy_version=:pol,
                   paper_ready=:paper, live_ready=FALSE, decision_rationale=:why,
                   certification_expires_at=:exp,
                   certified_at=CASE WHEN :cs = 'CERTIFIED' THEN clock_timestamp() ELSE certified_at END,
                   certified_by=:by, updated_at=clock_timestamp()
                 WHERE strategy_id=:id
                """)
            .param("cs", certificationStatus).param("pol", policyVersion).param("paper", paperReady)
            .param("why", rationale).param("exp", expiresAt == null ? null : java.sql.Timestamp.from(expiresAt))
            .param("by", certifiedBy).param("id", strategyId)
            .update();
        if (changed != 1) throw new IllegalStateException("Eligibility row missing for " + strategyId);
    }

    /** Append-only audit of a certification decision (the table rejects UPDATE and DELETE). */
    public void appendAudit(String strategyId, String fromStatus, String toStatus, String policyVersion,
            String actor, String rationale, java.time.Instant expiresAt, String evidenceSnapshotJson,
            boolean paperGranted) {
        jdbc.sql("""
                INSERT INTO intraday_certification_decision_audit
                  (strategy_id,from_certification_status,to_certification_status,policy_version,actor,
                   rationale,expires_at,evidence_snapshot,paper_ready_granted,live_ready_granted)
                VALUES (:id,:from,:to,:pol,:actor,:why,:exp,:evi,:paper,FALSE)
                """)
            .param("id", strategyId).param("from", fromStatus).param("to", toStatus)
            .param("pol", policyVersion).param("actor", actor).param("why", rationale)
            .param("exp", expiresAt == null ? null : java.sql.Timestamp.from(expiresAt))
            .param("evi", evidenceSnapshotJson).param("paper", paperGranted)
            .update();
    }

    public Optional<IntradayStrategyEligibility> find(String strategyId) {
        return jdbc.sql("SELECT * FROM intraday_strategy_eligibility WHERE strategy_id=:id")
            .param("id", strategyId).query(this::map).optional();
    }

    public List<IntradayStrategyEligibility> findIntradayScope() {
        return jdbc.sql("SELECT * FROM intraday_strategy_eligibility WHERE intraday_in_scope=TRUE ORDER BY strategy_id")
            .query(this::map).list();
    }

    public long count() {
        Long n = jdbc.sql("SELECT count(*) FROM intraday_strategy_eligibility").query(Long.class).single();
        return n == null ? 0 : n;
    }

    private String toJson(List<String> refs) {
        try {
            return json.writeValueAsString(refs == null ? List.of() : refs);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid evidence refs", e);
        }
    }

    private IntradayStrategyEligibility map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        List<String> horizons = splitCsv(rs.getString("trading_horizons"));
        List<String> evidence;
        try {
            String raw = rs.getString("evidence_refs");
            evidence = raw == null || raw.isBlank() ? List.of()
                : json.readValue(raw, json.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException e) {
            evidence = List.of();
        }
        return new IntradayStrategyEligibility(
            rs.getString("strategy_id"), rs.getString("name"), rs.getString("family"),
            rs.getString("asset_class"), horizons, rs.getBoolean("intraday_in_scope"),
            rs.getString("intraday_classification"), rs.getString("implementation_status"),
            rs.getString("data_requirements"), rs.getString("data_readiness"),
            rs.getString("evaluation_status"), rs.getString("certification_status"),
            rs.getString("certification_policy_version"), rs.getString("backtest_result"),
            rs.getString("oos_result"), rs.getBoolean("paper_ready"), rs.getBoolean("live_ready"),
            rs.getString("blocking_reasons"), evidence,
            instant(rs, "evaluated_at"), instant(rs, "certified_at"),
            rs.getString("certified_by"), instant(rs, "updated_at"),
            instant(rs, "certification_expires_at"));
    }

    private static java.time.Instant instant(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        java.sql.Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private static List<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return List.of(csv.split(","));
    }
}
