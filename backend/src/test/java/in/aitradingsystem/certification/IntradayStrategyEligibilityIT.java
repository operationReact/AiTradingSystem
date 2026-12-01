package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.*;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Integration tests for the P02-06 registry. Isolation: this class resets ONLY the fixed test strategy
 * ids (strategy.STR-001/002) and a dedicated TEST policy version, all in test code, never against a
 * production dataset. The certification audit table is append-only by design, so assertions count rows
 * before and after instead of relying on a clean table.
 */
class IntradayStrategyEligibilityIT extends AbstractPostgresIT {
    private static final String TEST_POLICY = "it-test-policy.v1";
    @Autowired IntradayStrategyEligibilityService service;
    @Autowired IntradayStrategyEligibilityRepository repository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void resetFixtures() {
        service.seedFromClassification();
        jdbc.update("""
                UPDATE intraday_strategy_eligibility
                   SET evaluation_status='PENDING', certification_status='NOT_CERTIFIED',
                       backtest_result=NULL, oos_result=NULL, paper_ready=FALSE, live_ready=FALSE,
                       certification_policy_version=NULL, evidence_refs='[]', blocking_reasons='',
                       evaluated_at=NULL, certified_at=NULL, certified_by=NULL,
                       certification_expires_at=NULL, decision_rationale=NULL
                 WHERE strategy_id IN ('strategy.STR-001','strategy.STR-002')
                """);
        // Test-only APPROVED policy with recorded thresholds, so the positive path can be exercised.
        // This row exists only in the test database and is never a production approval.
        jdbc.update("""
                INSERT INTO intraday_certification_policy
                  (policy_version,status,acceptance_thresholds,max_validity_days,approved_by,approved_at)
                VALUES (?,'APPROVED','{"test":true}'::jsonb,90,'it-fixture',clock_timestamp())
                ON CONFLICT (policy_version) DO UPDATE SET status='APPROVED',
                  acceptance_thresholds=EXCLUDED.acceptance_thresholds, max_validity_days=90,
                  approved_by='it-fixture', approved_at=clock_timestamp()
                """, TEST_POLICY);
    }

    @Test void seedingMatchesTheProvisionalScopeAndNothingIsExecutableByDefault() {
        assertThat(repository.count()).isGreaterThanOrEqualTo(135);
        var summary = service.summary();
        assertThat(summary.totalIntradayScope()).isGreaterThanOrEqualTo(135);
        assertThat(summary.dataFeasible()).isGreaterThanOrEqualTo(103);
        assertThat(summary.dataBlocked()).isGreaterThanOrEqualTo(32);
        assertThat(summary.certified()).isZero();
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();
        assertThat(service.executableForPaper("strategy.DOES-NOT-EXIST")).isFalse();
    }

    @Test void refusedCertificationWritesNothingAndIsNeverExecutable() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS",
            "BLOCKED", TEST_POLICY, "", List.of("backtest:run-1")); // OOS not PASS -> must refuse
        int auditBefore = auditCount("strategy.STR-001");
        assertThatThrownBy(() -> service.recordCertificationDecision("strategy.STR-001", "CERTIFIED",
            TEST_POLICY, true, false, "operator@test", Instant.now().plusSeconds(86400L * 30),
            "owner review"))
            .isInstanceOf(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class)
            .satisfies(ex -> assertThat(((IntradayStrategyEligibilityService.CertificationDecisionRefusedException) ex)
                .reasons()).contains("OUT_OF_SAMPLE_EVIDENCE_MISSING"));
        assertThat(repository.find("strategy.STR-001").orElseThrow().certificationStatus())
            .isEqualTo("POLICY_PENDING");
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();
        assertThat(auditCount("strategy.STR-001")).isEqualTo(auditBefore);
    }

    @Test void copiedPassFlagsAndFabricatedRunIdsCannotCertify() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS",
            "PASS", TEST_POLICY, "", List.of(
                "backtest:11111111-1111-1111-1111-111111111111",
                "walkforward:22222222-2222-2222-2222-222222222222"));
        int auditBefore = auditCount("strategy.STR-001");
        assertThatThrownBy(() -> service.recordCertificationDecision("strategy.STR-001", "CERTIFIED",
            TEST_POLICY, true, false, "operator@test", Instant.now().plusSeconds(86400L * 30),
            "Review attempted without persisted source runs"))
            .isInstanceOf(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class)
            .satisfies(ex -> assertThat(((IntradayStrategyEligibilityService.CertificationDecisionRefusedException) ex)
                .reasons()).contains("PERSISTED_EVIDENCE_MISMATCH"));
        var row = repository.find("strategy.STR-001").orElseThrow();
        assertThat(row.certificationStatus()).isEqualTo("POLICY_PENDING");
        assertThat(row.paperReady()).isFalse();
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();
        assertThat(auditCount("strategy.STR-001")).isEqualTo(auditBefore);
    }

    @Test void liveRequestedInCertificationIsRefusedAndNothingIsWritten() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS",
            "PASS", TEST_POLICY, "", List.of("backtest:run-1"));
        assertThatThrownBy(() -> service.recordCertificationDecision("strategy.STR-001", "CERTIFIED",
            TEST_POLICY, true, true, "operator@test", Instant.now().plusSeconds(86400L * 30), "try live"))
            .isInstanceOf(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class)
            .satisfies(ex -> assertThat(((IntradayStrategyEligibilityService.CertificationDecisionRefusedException) ex)
                .reasons()).contains("LIVE_NOT_GRANTED_BY_CERTIFICATION"));
        assertThat(repository.find("strategy.STR-001").orElseThrow().certificationStatus())
            .isEqualTo("POLICY_PENDING");
    }

    @Test void databaseRejectsReadinessWithoutACertifiedDecisionAndAnExpiryForCertified() {
        // Defense in depth below the application gate: paper readiness needs CERTIFIED.
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE intraday_strategy_eligibility SET certification_status='REJECTED', paper_ready=TRUE
                 WHERE strategy_id='strategy.STR-002'
                """)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        // A CERTIFIED row must carry an expiry.
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE intraday_strategy_eligibility SET certification_status='CERTIFIED', paper_ready=TRUE,
                       certification_expires_at=NULL WHERE strategy_id='strategy.STR-002'
                """)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void unpersistedEvidenceIsNeverWrittenToTheDecisionAudit() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS",
            "PASS", TEST_POLICY, "", List.of("backtest:run-1"));
        int auditBefore = auditCount("strategy.STR-001");
        assertThatThrownBy(() -> service.recordCertificationDecision("strategy.STR-001", "CERTIFIED",
            TEST_POLICY, true, false, "operator@test", Instant.now().plusSeconds(86400L * 30),
            "audit must stay empty without source evidence"))
            .isInstanceOf(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class);
        assertThat(auditCount("strategy.STR-001")).isEqualTo(auditBefore);
    }

    @Test void auditRowsAreAppendOnly() {
        repository.appendAudit("strategy.STR-001", "NOT_CERTIFIED", "REJECTED", TEST_POLICY,
            "operator@test", "test-only audit fixture", null, "[]", false);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE intraday_certification_decision_audit SET rationale='tampered' WHERE strategy_id='strategy.STR-001'"))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    private int auditCount(String strategyId) {
        Integer n = jdbc.queryForObject(
            "SELECT count(*) FROM intraday_certification_decision_audit WHERE strategy_id=?",
            Integer.class, strategyId);
        return n == null ? 0 : n;
    }
}
