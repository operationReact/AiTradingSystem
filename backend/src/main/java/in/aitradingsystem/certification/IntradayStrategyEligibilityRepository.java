package in.aitradingsystem.certification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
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

    /** Insert or update only the seeded definition columns; never touches evaluation fields. */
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
     * Record a certification outcome from the orchestrator. Paper/live readiness is derived from the
     * outcome and never set true without a PASS (also enforced by table CHECK constraints).
     */
    public void recordEvaluation(String strategyId, String policyVersion, String backtestResult,
            String oosResult, String certificationStatus, boolean paperReady, boolean liveReady,
            String blockingReasons, List<String> evidenceRefs) {
        String evidence;
        try {
            evidence = json.writeValueAsString(evidenceRefs == null ? List.of() : evidenceRefs);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid evidence refs", e);
        }
        int changed = jdbc.sql("""
                UPDATE intraday_strategy_eligibility SET
                   certification_policy_version=:pol, backtest_result=:bt, oos_result=:oos,
                   certification_status=:status, paper_ready=:paper, live_ready=:live,
                   blocking_reasons=:block, evidence_refs=:ev,
                   evaluated_at=clock_timestamp(), updated_at=clock_timestamp()
                 WHERE strategy_id=:id
                """)
            .param("pol", policyVersion).param("bt", backtestResult).param("oos", oosResult)
            .param("status", certificationStatus).param("paper", paperReady).param("live", liveReady)
            .param("block", blockingReasons == null ? "" : blockingReasons).param("ev", evidence)
            .param("id", strategyId)
            .update();
        if (changed != 1) {
            throw new IllegalStateException("Eligibility row missing for " + strategyId);
        }
    }

    public Optional<IntradayStrategyEligibility> find(String strategyId) {
        return jdbc.sql("SELECT * FROM intraday_strategy_eligibility WHERE strategy_id=:id")
            .param("id", strategyId).query(this::map).optional();
    }

    public List<IntradayStrategyEligibility> findIntradayScope() {
        return jdbc.sql("""
                SELECT * FROM intraday_strategy_eligibility WHERE intraday_in_scope=TRUE
                 ORDER BY strategy_id
                """).query(this::map).list();
    }

    public long count() {
        Long n = jdbc.sql("SELECT count(*) FROM intraday_strategy_eligibility").query(Long.class).single();
        return n == null ? 0 : n;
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
        java.sql.Timestamp evaluated = rs.getTimestamp("evaluated_at");
        java.sql.Timestamp updated = rs.getTimestamp("updated_at");
        return new IntradayStrategyEligibility(
            rs.getString("strategy_id"), rs.getString("name"), rs.getString("family"),
            rs.getString("asset_class"), horizons, rs.getBoolean("intraday_in_scope"),
            rs.getString("intraday_classification"), rs.getString("implementation_status"),
            rs.getString("data_requirements"), rs.getString("data_readiness"),
            rs.getString("certification_policy_version"), rs.getString("backtest_result"),
            rs.getString("oos_result"), rs.getString("certification_status"),
            rs.getBoolean("paper_ready"), rs.getBoolean("live_ready"),
            rs.getString("blocking_reasons"), evidence,
            evaluated == null ? null : evaluated.toInstant(),
            updated == null ? null : updated.toInstant());
    }

    private static List<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return List.of(csv.split(","));
    }
}
