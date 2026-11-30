package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.*;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class IntradayStrategyEligibilityIT extends AbstractPostgresIT {
    @Autowired IntradayStrategyEligibilityService service;
    @Autowired IntradayStrategyEligibilityRepository repository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void seedAndResetFixtures() {
        // The IT suite shares one database and context; other ITs mutate eligibility rows. Seed
        // definitions idempotently, then reset ONLY the specific fixture rows this class asserts on,
        // by exact strategy id, to a clean baseline so the test is order-independent. This reset lives
        // in test code only and targets fixed test strategy ids, never a production dataset.
        service.seedFromClassification();
        jdbc.update("""
                UPDATE intraday_strategy_eligibility
                   SET evaluation_status='PENDING', certification_status='NOT_CERTIFIED',
                       backtest_result=NULL, oos_result=NULL, paper_ready=FALSE, live_ready=FALSE,
                       certification_policy_version=NULL, evidence_refs='[]', blocking_reasons='',
                       evaluated_at=NULL, certified_at=NULL, certified_by=NULL
                 WHERE strategy_id IN ('strategy.STR-001','strategy.STR-002')
                """);
    }

    @Test void completedEvaluationIsNotCertifiedAndOnlyAnOperatorDecisionGrantsExecution() {
        assertThat(repository.count()).isGreaterThanOrEqualTo(135);
        var summary = service.summary();
        assertThat(summary.totalIntradayScope()).isEqualTo(135);
        assertThat(summary.dataFeasible()).isEqualTo(103);
        assertThat(summary.dataBlocked()).isEqualTo(32);
        assertThat(summary.certified()).isZero();

        var sma = repository.find("strategy.STR-001").orElseThrow();
        assertThat(sma.evaluationStatus()).isEqualTo("PENDING");
        assertThat(sma.certificationStatus()).isEqualTo("NOT_CERTIFIED");
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();
        // Fail-closed: a strategy with no row is never executable.
        assertThat(service.executableForPaper("strategy.DOES-NOT-EXIST")).isFalse();

        // A COMPLETED evaluation is POLICY_PENDING, NOT certified, and still not executable.
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING",
            "PASS", "PASS", "p00-03.v1", "", List.of("backtest:run-1"));
        assertThat(repository.find("strategy.STR-001").orElseThrow().certificationStatus())
            .isEqualTo("POLICY_PENDING");
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();

        // Only an explicit CERTIFIED decision with paper readiness makes it paper-executable.
        service.recordCertificationDecision("strategy.STR-001", "CERTIFIED", "p00-03.v1",
            true, false, "operator@test", "");
        assertThat(service.executableForPaper("strategy.STR-001")).isTrue();
        assertThat(service.executableForLive("strategy.STR-001")).isFalse();
        assertThat(service.summary().certified()).isEqualTo(1);

        // Live requires a live decision too.
        service.recordCertificationDecision("strategy.STR-001", "CERTIFIED", "p00-03.v1",
            true, true, "operator@test", "");
        assertThat(service.executableForLive("strategy.STR-001")).isTrue();
    }

    @Test void readinessCannotBeSetWithoutaCertifiedDecision() {
        // DB CHECK: paper_ready requires certification_status='CERTIFIED'. A REJECTED decision with
        // paper_ready=true must be refused at the database.
        assertThatThrownBy(() -> repository.recordCertificationDecision("strategy.STR-002", "REJECTED",
            "p00-03.v1", true, false, "operator@test", "rejected"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(service.executableForPaper("strategy.STR-002")).isFalse();
    }
}
