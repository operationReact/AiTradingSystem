package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExecutionEligibilityRulesTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String SMA = "SMA_TREND_VOLUME_V1";
    private static final String UNMAPPED = "VWAP_MOMENTUM_V1";

    private static IntradayStrategyEligibility rec(String cert, String data, boolean paper,
            boolean live, Instant expires) {
        return new IntradayStrategyEligibility("strategy.STR-001", "SMA Cross", "Trend Following", "EQUITY",
            List.of("INTRADAY"), true, "ELIGIBLE_PROPOSED", "TESTED", "OHLCV candles", data, "COMPLETED",
            cert, "p00-03.v1", "PASS", "PASS", paper, live, "", List.of(), null, null, null, null, expires);
    }

    private static final IntradayStrategyEligibility CERTIFIED_PAPER_READY =
            rec("CERTIFIED", "READY", true, false, NOW.plusSeconds(86400));
    private static final IntradayStrategyEligibility CERTIFIED_LIVE_READY =
            rec("CERTIFIED", "READY", true, true, NOW.plusSeconds(86400));

    @Test void researchNeverPlacesAnOrderAndNeedsNoGate() {
        var d = ExecutionEligibilityRules.decide(ExecutionContext.RESEARCH, UNMAPPED, null, NOW);
        assertThat(d.allowed()).isTrue();
        assertThat(d.brokerDispatchPermitted()).isFalse();
        assertThat(ExecutionContext.RESEARCH.mayPlaceOrder()).isFalse();
    }

    @Test void missingExecutionContextIsRefused() {
        assertThat(ExecutionEligibilityRules.decide(null, SMA, CERTIFIED_PAPER_READY, NOW).reason())
            .isEqualTo("EXECUTION_CONTEXT_REQUIRED");
    }

    @Test void unknownOrUnmappedStrategyIsRefusedForEveryOrderContext() {
        for (var ctx : List.of(ExecutionContext.CONTROLLED_PAPER_EVALUATION,
                ExecutionContext.AUTOMATED_PAPER, ExecutionContext.LIVE)) {
            assertThat(ExecutionEligibilityRules.decide(ctx, "MADE_UP_STRATEGY", CERTIFIED_LIVE_READY, NOW).allowed())
                .as(ctx.name()).isFalse();
            assertThat(ExecutionEligibilityRules.decide(ctx, UNMAPPED, CERTIFIED_LIVE_READY, NOW).reason())
                .isEqualTo("UNMAPPED_OR_UNKNOWN_STRATEGY");
        }
    }

    @Test void mappedStrategyWithNoRegistryRowIsRefused() {
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA, null, NOW).reason())
            .isEqualTo("STRATEGY_NOT_IN_REGISTRY");
    }

    @Test void controlledPaperEvaluationIsAvailableWithoutCertificationButNeverDispatches() {
        var uncertified = rec("POLICY_PENDING", "READY", false, false, null);
        var d = ExecutionEligibilityRules.decide(ExecutionContext.CONTROLLED_PAPER_EVALUATION, SMA, uncertified, NOW);
        assertThat(d.allowed()).isTrue();
        assertThat(d.brokerDispatchPermitted()).isFalse();
        assertThat(ExecutionContext.CONTROLLED_PAPER_EVALUATION.mayDispatchToBroker()).isFalse();
    }

    @Test void automatedPaperRequiresCertificationPaperReadinessAndReadyData() {
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA,
                rec("POLICY_PENDING", "READY", false, false, null), NOW).reason()).isEqualTo("NOT_CERTIFIED");
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA,
                rec("CERTIFIED", "READY", false, false, NOW.plusSeconds(60)), NOW).reason())
            .isEqualTo("PAPER_NOT_READY");
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA,
                rec("CERTIFIED", "BLOCKED", true, false, NOW.plusSeconds(60)), NOW).reason())
            .isEqualTo("DATA_NOT_READY");
        var ok = ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA, CERTIFIED_PAPER_READY, NOW);
        assertThat(ok.allowed()).isTrue();
        assertThat(ok.brokerDispatchPermitted()).isFalse();
    }

    @Test void expiredCertificationIsRejected() {
        var expired = rec("CERTIFIED", "READY", true, false, NOW.minusSeconds(1));
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA, expired, NOW).reason())
            .isEqualTo("CERTIFICATION_EXPIRED");
        var noExpiry = rec("CERTIFIED", "READY", true, false, null);
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.AUTOMATED_PAPER, SMA, noExpiry, NOW).allowed())
            .isFalse();
    }

    @Test void liveRequiresCertificationPaperLiveFlagAndReadyData() {
        var paperOnly = CERTIFIED_PAPER_READY;
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.LIVE, SMA, paperOnly, NOW).reason())
            .isEqualTo("LIVE_NOT_PERMITTED");
        var live = ExecutionEligibilityRules.decide(ExecutionContext.LIVE, SMA, CERTIFIED_LIVE_READY, NOW);
        assertThat(live.allowed()).isTrue();
        // Only LIVE may ever reach a broker, and only after the gate passes.
        assertThat(live.brokerDispatchPermitted()).isTrue();
        assertThat(ExecutionContext.LIVE.mayDispatchToBroker()).isTrue();
        assertThat(ExecutionContext.AUTOMATED_PAPER.mayDispatchToBroker()).isFalse();
        assertThat(ExecutionContext.CONTROLLED_PAPER_EVALUATION.mayDispatchToBroker()).isFalse();
    }

    @Test void liveIsRejectedOnExpiredCertificationEvenWhenLiveFlagSet() {
        var expiredLive = rec("CERTIFIED", "READY", true, true, NOW.minusSeconds(5));
        assertThat(ExecutionEligibilityRules.decide(ExecutionContext.LIVE, SMA, expiredLive, NOW).allowed())
            .isFalse();
    }

    @Test void exactMappingsAreLimitedToTheThreeMindAttestations() {
        assertThat(ExecutionEligibilityRules.EXACT_REGISTRY_IDS).hasSize(3);
        assertThat(ExecutionEligibilityRules.registryIdFor(SMA)).isEqualTo("strategy.STR-001");
        assertThat(ExecutionEligibilityRules.registryIdFor(UNMAPPED)).isNull();
    }
}
