package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.execution.OrderExecutionMode;
import in.aitradingsystem.execution.TradingExecutionAuthority;
import in.aitradingsystem.paper.AutomatedPaperOrderService;
import in.aitradingsystem.paper.OrderCommand;
import in.aitradingsystem.paper.PaperOrderService;
import in.aitradingsystem.paper.PaperViews;
import in.aitradingsystem.strategy.StrategySignal;
import in.aitradingsystem.strategy.StrategySignalRepository;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * End-to-end boundary proof: the REAL registry, REAL execution guard and REAL database decide whether an
 * automated PAPER signal may reach the order service. Only the order service and signal source are
 * mocked, so "no order was placed" is asserted on the true decision path, not on a stub.
 *
 * <p>Isolation: resets only the fixed test strategy id strategy.STR-001 and a test-only policy version.
 */
class ExecutionBoundaryIT extends AbstractPostgresIT {
    private static final String TEST_POLICY = "it-boundary-policy.v1";
    private static final Instant NOW = Instant.now();
    @Autowired IntradayStrategyEligibilityService eligibility;
    @Autowired IntradayStrategyEligibilityRepository repository;
    @Autowired ExecutionEligibilityGuard guard;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void resetFixture() {
        eligibility.seedFromClassification();
        jdbc.update("""
                UPDATE intraday_strategy_eligibility
                   SET evaluation_status='PENDING', certification_status='NOT_CERTIFIED', backtest_result=NULL,
                       oos_result=NULL, paper_ready=FALSE, live_ready=FALSE, certification_policy_version=NULL,
                       evidence_refs='[]', certification_expires_at=NULL, decision_rationale=NULL,
                       certified_at=NULL, certified_by=NULL
                 WHERE strategy_id='strategy.STR-001'
                """);
        jdbc.update("""
                INSERT INTO intraday_certification_policy (policy_version,status,acceptance_thresholds,max_validity_days,approved_by,approved_at)
                VALUES (?,'APPROVED','{"test":true}'::jsonb,90,'it-fixture',clock_timestamp())
                ON CONFLICT (policy_version) DO UPDATE SET status='APPROVED', approved_by='it-fixture',
                  acceptance_thresholds=EXCLUDED.acceptance_thresholds, max_validity_days=90, approved_at=clock_timestamp()
                """, TEST_POLICY);
    }

    @Test void uncertifiedStrategyCannotDriveAnyAutomatedPaperOrder() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS", "PASS",
            TEST_POLICY, "", List.of("backtest:run-1"));
        var orders = runAutomatedWith("sig-uncertified");
        verify(orders, never()).placeOrder(any(OrderCommand.class), any());
    }

    @Test void fabricatedEvidenceCannotCertifyOrDriveAnAutomatedPaperOrder() {
        repository.recordEvaluationOutcome("strategy.STR-001", "COMPLETED", "POLICY_PENDING", "PASS", "PASS",
            TEST_POLICY, "", List.of("backtest:run-1"));
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
            eligibility.recordCertificationDecision("strategy.STR-001", "CERTIFIED", TEST_POLICY, true, false,
                "operator@test", Instant.now().plusSeconds(86400L * 30), "boundary test decision")))
            .isInstanceOf(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class);
        var row = repository.find("strategy.STR-001").orElseThrow();
        assertThat(row.certificationStatus()).isEqualTo("POLICY_PENDING");
        assertThat(row.paperReady()).isFalse();
        var orders = runAutomatedWith("sig-fabricated");
        verify(orders, never()).placeOrder(any(OrderCommand.class), any());
    }

    @Test void expiredCertificationCannotDriveAnAutomatedPaperOrder() {
        // Isolate the expiry guard with a deliberately expired test-only registry fixture. This bypasses
        // the service solely to model a previously recorded decision whose validity has elapsed.
        jdbc.update("""
                UPDATE intraday_strategy_eligibility
                   SET evaluation_status='COMPLETED', certification_status='CERTIFIED',
                       certification_policy_version=?, backtest_result='PASS', oos_result='PASS',
                       paper_ready=TRUE, live_ready=FALSE,
                       certification_expires_at=now() - interval '1 minute'
                 WHERE strategy_id='strategy.STR-001'
                """, TEST_POLICY);
        var orders = runAutomatedWith("sig-expired");
        verify(orders, never()).placeOrder(any(OrderCommand.class), any());
    }

    @Test void unknownStrategyCodeCannotDriveAnAutomatedPaperOrder() {
        var orders = runAutomatedWith("sig-unknown", "MADE_UP_STRATEGY_V9");
        verify(orders, never()).placeOrder(any(OrderCommand.class), any());
    }

    @Test void controlledAndResearchContextsRemainAvailableWithoutCertification() {
        assertThat(guard.check(ExecutionContext.RESEARCH, "SMA_TREND_VOLUME_V1").allowed()).isTrue();
        assertThat(guard.check(ExecutionContext.CONTROLLED_PAPER_EVALUATION, "SMA_TREND_VOLUME_V1").allowed())
            .isTrue();
        assertThat(guard.check(ExecutionContext.CONTROLLED_PAPER_EVALUATION, "SMA_TREND_VOLUME_V1")
            .brokerDispatchPermitted()).isFalse();
        // The same uncertified strategy is refused the moment it is used for an executable context.
        assertThat(guard.check(ExecutionContext.AUTOMATED_PAPER, "SMA_TREND_VOLUME_V1").allowed()).isFalse();
        assertThat(guard.check(ExecutionContext.LIVE, "SMA_TREND_VOLUME_V1").allowed()).isFalse();
    }

    /** Do not leave a certified fixture behind for other suites that share this database. */
    @org.junit.jupiter.api.AfterEach void restoreUncertifiedFixture() {
        jdbc.update("""
                UPDATE intraday_strategy_eligibility
                   SET evaluation_status='PENDING', certification_status='NOT_CERTIFIED', backtest_result=NULL,
                       oos_result=NULL, paper_ready=FALSE, live_ready=FALSE, certification_policy_version=NULL,
                       evidence_refs='[]', certification_expires_at=NULL, decision_rationale=NULL,
                       certified_at=NULL, certified_by=NULL
                 WHERE strategy_id='strategy.STR-001'
                """);
    }

    private PaperOrderService runAutomatedWith(String signalId) {
        return runAutomatedWith(signalId, "SMA_TREND_VOLUME_V1");
    }

    private PaperOrderService runAutomatedWith(String signalId, String strategyCode) {
        var authority = mock(TradingExecutionAuthority.class);
        var signals = mock(StrategySignalRepository.class);
        var orders = mock(PaperOrderService.class);
        var audit = mock(AuditService.class);
        when(authority.current()).thenReturn(new TradingExecutionAuthority.Snapshot("PAPER", OrderExecutionMode.AUTOMATED));
        when(orders.placeOrder(any(OrderCommand.class), anyString())).thenReturn(
            new PaperViews.OrderResult(null, null, null, false));
        var signal = new StrategySignal(signalId, 101L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", "BUY", strategyCode,
            new BigDecimal("100.00"), new BigDecimal("99.00"), new BigDecimal("102.00"),
            new BigDecimal("100.10"), new BigDecimal("99.90"), new BigDecimal("1000"),
            new BigDecimal("1500"), 0.85, List.of("TEST"), "TEST", NOW, NOW, "CANDIDATE_NOT_EXECUTABLE");
        when(signals.recent(20)).thenReturn(List.of(signal));
        new AutomatedPaperOrderService(authority, signals, orders, audit, guard, 1, 20).runOnce();
        return orders;
    }
}
