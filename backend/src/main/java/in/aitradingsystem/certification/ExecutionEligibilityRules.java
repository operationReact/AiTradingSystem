package in.aitradingsystem.certification;

import in.aitradingsystem.backtest.SmaBacktestEngine;
import in.aitradingsystem.mind.MindPaperCycleService;
import java.time.Instant;
import java.util.Map;

/**
 * Pure, fail-closed execution-eligibility rules. Side-effect free so every branch is unit-testable.
 *
 * <p>The strategy-code mapping only contains EXACT attestations already made by the Mind layer
 * (SMA, ORB, RSI). Strategies without an exact mapping (VWAP, MA reclaim, volume breakout, ...) are
 * refused for every context that can place an order, rather than being matched approximately.
 */
public final class ExecutionEligibilityRules {
    private ExecutionEligibilityRules() {}

    /** Exact code -> registry id attestations. Anything absent is UNMAPPED and refused. */
    static final Map<String, String> EXACT_REGISTRY_IDS = Map.of(
            SmaBacktestEngine.STRATEGY_VERSION, "strategy.STR-001",
            MindPaperCycleService.ORB_STRATEGY_CODE, "strategy.STR-024",
            MindPaperCycleService.RSI_REVERSAL_STRATEGY_CODE, "strategy.STR-036");

    public static String registryIdFor(String strategyCode) {
        return strategyCode == null ? null : EXACT_REGISTRY_IDS.get(strategyCode);
    }

    public record Decision(boolean allowed, String reason, boolean brokerDispatchPermitted) {
        static Decision allow(String reason, boolean broker) { return new Decision(true, reason, broker); }
        static Decision deny(String reason) { return new Decision(false, reason, false); }
    }

    /**
     * @param context server-decided context (never client-supplied)
     * @param strategyCode the strategy code the order was produced by
     * @param record the registry row for the mapped strategy, or null when absent
     * @param now the evaluation instant, used for expiry
     */
    public static Decision decide(ExecutionContext context, String strategyCode,
            IntradayStrategyEligibility record, Instant now) {
        if (context == null) return Decision.deny("EXECUTION_CONTEXT_REQUIRED");
        if (context == ExecutionContext.RESEARCH) {
            // Research never places an order, so no strategy gate is required.
            return Decision.allow("RESEARCH_ONLY_NO_ORDER", false);
        }
        String registryId = registryIdFor(strategyCode);
        if (registryId == null) return Decision.deny("UNMAPPED_OR_UNKNOWN_STRATEGY");
        if (record == null) return Decision.deny("STRATEGY_NOT_IN_REGISTRY");
        if (context == ExecutionContext.CONTROLLED_PAPER_EVALUATION) {
            // Controlled evaluation is paper-only and explicitly NOT a certification. It is allowed
            // without final certification, but can never reach a broker.
            return Decision.allow("CONTROLLED_PAPER_EVALUATION_NOT_CERTIFIED", false);
        }
        boolean certifiedNow = "CERTIFIED".equals(record.certificationStatus())
                && record.certificationExpiresAt() != null
                && now != null && record.certificationExpiresAt().isAfter(now);
        if (context == ExecutionContext.AUTOMATED_PAPER) {
            if (!"CERTIFIED".equals(record.certificationStatus())) return Decision.deny("NOT_CERTIFIED");
            if (!certifiedNow) return Decision.deny("CERTIFICATION_EXPIRED");
            if (!record.paperReady()) return Decision.deny("PAPER_NOT_READY");
            if (!"READY".equals(record.dataReadiness())) return Decision.deny("DATA_NOT_READY");
            return Decision.allow("CERTIFIED_PAPER_EXECUTION", false);
        }
        // LIVE: certification plus explicit live permission. Owner approvals, broker authorization and
        // risk controls are enforced by the live order path in addition to this gate.
        if (!certifiedNow) return Decision.deny("NOT_CERTIFIED_OR_EXPIRED");
        if (!record.paperReady()) return Decision.deny("PAPER_NOT_READY");
        if (!record.liveReady()) return Decision.deny("LIVE_NOT_PERMITTED");
        if (!"READY".equals(record.dataReadiness())) return Decision.deny("DATA_NOT_READY");
        return Decision.allow("CERTIFIED_LIVE_PERMITTED_PENDING_OWNER_CONTROLS", true);
    }
}
