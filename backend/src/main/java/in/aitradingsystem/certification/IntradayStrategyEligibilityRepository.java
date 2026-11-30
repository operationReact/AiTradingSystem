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
                 WHERE strategy_id=:id
                """)
            .param("ev", evaluationStatus).param("cs", certificationStatus).param("pol", policyVersion)
            .param("bt", backtestResult).param("oos", oosResult)
            .param("block", blockingReasons == null ? "" : blockingReasons)
            .param("evi", toJson(evidenceRefs)).param("id", strategyId)
            .update();
        if (changed != 1) throw new IllegalStateException("Eligibility row missing for " + strategyId);
    }

    /**
     * Record a CERTIFICATION decision (operator/owner only). This is the only path that may set
     * {@code CERTIFIED} and the only path that may enable paper/live readiness. The agent never calls
     * this; it is reached through an authenticated operator workflow.
     */
    public void recordCertificationDecision(String strategyId, String certificationStatus,
            String policyVersion, boolean paperReady, boolean liveReady, String certifiedBy,
            String blockingReasons) {
        int changed = jdbc.sql("""
                UPDATE intraday_strategy_eligibility SET
                   certification_status=:cs, certification_policy_version=:pol,
                   paper_ready=:paper, live_ready=:live, blocking_reasons=:block,
                   certified_at=clock_timestamp(), certified_by=:by, updated_at=clock_timestamp()
                 WHERE strategy_id=:id
                """)
            .param("cs", certificationStatus).param("pol", policyVersion).param("paper", paperReady)
            .param("live", liveReady).param("block", blockingReasons == null ? "" : blockingReasons)
            .param("by", certifiedBy).param("id", strategyId)
            .update();
        if (changed != 1) throw new IllegalStateException("Eligibility row missing for " + strategyId);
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
            rs.getString("certified_by"), instant(rs, "updated_at"));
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
