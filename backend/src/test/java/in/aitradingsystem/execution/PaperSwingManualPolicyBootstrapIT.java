package in.aitradingsystem.execution;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.risk.ExecutionMode;
import in.aitradingsystem.support.AbstractPostgresIT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class PaperSwingManualPolicyBootstrapIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired AuditService audit;
    @Autowired ExecutionPolicyService policies;

    @AfterEach
    void cleanup() {
        jdbc.sql("DELETE FROM execution_policy WHERE created_by = :c")
            .param("c", PaperSwingManualPolicyBootstrap.CREATED_BY).update();
    }

    @Test
    void createsOnePaperOnlyManualSwingPolicyWithExactCaps() {
        var bootstrap = new PaperSwingManualPolicyBootstrap(jdbc, audit);
        bootstrap.ensurePolicy();
        bootstrap.ensurePolicy();

        assertThat(jdbc.sql("SELECT count(*) FROM execution_policy WHERE created_by = :c")
            .param("c", PaperSwingManualPolicyBootstrap.CREATED_BY).query(Integer.class).single()).isEqualTo(1);
        var row = jdbc.sql("""
            SELECT execution_mode, strategy, trading_style, approval_mode, max_order_notional, max_daily_trades,
                   max_gross_exposure, max_daily_loss, session_start::text, session_end::text, active
              FROM execution_policy WHERE policy_version = :v
            """).param("v", PaperSwingManualPolicyBootstrap.POLICY_VERSION).query().singleRow();
        assertThat(row.get("execution_mode")).isEqualTo("PAPER");
        assertThat(row.get("strategy")).isEqualTo("PAPER_MANUAL");
        assertThat(row.get("trading_style")).isEqualTo("SWING");
        assertThat(row.get("approval_mode")).isEqualTo("MANUAL");
        assertThat((java.math.BigDecimal) row.get("max_order_notional")).isEqualByComparingTo("10000.00");
        assertThat(row.get("max_daily_trades")).isEqualTo(2);
        assertThat((java.math.BigDecimal) row.get("max_gross_exposure")).isEqualByComparingTo("20000.00");
        assertThat((java.math.BigDecimal) row.get("max_daily_loss")).isEqualByComparingTo("1000.00");
        assertThat(row.get("session_start")).isEqualTo("09:20:00");
        assertThat(row.get("session_end")).isEqualTo("15:15:00");
        assertThat(row.get("active")).isEqualTo(true);

        var paperSwing = policies.resolvePolicy(ExecutionMode.PAPER, "PAPER_MANUAL", ExecutionPolicyTradingStyle.SWING);
        assertThat(paperSwing).isPresent();
        assertThat(paperSwing.get().approvalMode()).isEqualTo(ApprovalMode.MANUAL);
        assertThat(policies.resolvePolicy(ExecutionMode.LIVE, "PAPER_MANUAL", ExecutionPolicyTradingStyle.SWING)
            .filter(p -> p.policyVersion() == PaperSwingManualPolicyBootstrap.POLICY_VERSION)).isEmpty();
        assertThat(policies.resolvePolicy(ExecutionMode.PAPER, "PAPER_MANUAL", ExecutionPolicyTradingStyle.INTRADAY)
            .filter(p -> p.policyVersion() == PaperSwingManualPolicyBootstrap.POLICY_VERSION)).isEmpty();
        assertThat(policies.resolvePolicy(ExecutionMode.PAPER, "SOME_AUTOMATED_STRATEGY", ExecutionPolicyTradingStyle.SWING)
            .filter(p -> p.policyVersion() == PaperSwingManualPolicyBootstrap.POLICY_VERSION)).isEmpty();
    }
}
