package in.aitradingsystem.certification;

import java.time.Instant;
import java.util.List;

/**
 * P02-06 eligibility record for one Intraday-scope strategy. Definition fields (horizons, data
 * requirements, readiness) are seeded from the committed classification; evaluation fields
 * (certification/backtest/OOS, readiness flags, evidence) are written only by the P02-03 orchestrator.
 */
public record IntradayStrategyEligibility(
        String strategyId,
        String name,
        String family,
        String assetClass,
        List<String> tradingHorizons,
        boolean intradayInScope,
        String intradayClassification,
        String implementationStatus,
        String dataRequirements,
        String dataReadiness,              // READY | BLOCKED | UNKNOWN
        String certificationPolicyVersion, // null until evaluated
        String backtestResult,             // PASS | FAIL | BLOCKED | null
        String oosResult,                  // PASS | FAIL | BLOCKED | null
        String certificationStatus,        // NOT_EVALUATED | EVALUATING | PASS | FAIL | BLOCKED | EXPIRED
        boolean paperReady,
        boolean liveReady,
        String blockingReasons,
        List<String> evidenceRefs,
        Instant evaluatedAt,
        Instant updatedAt) {

    /** Executable for PAPER only when certification passed, paper is ready and data is ready. */
    public boolean executableForPaper() {
        return "PASS".equals(certificationStatus) && paperReady && "READY".equals(dataReadiness);
    }

    /** Executable for LIVE additionally requires the live-ready flag; never without paper readiness. */
    public boolean executableForLive() {
        return executableForPaper() && liveReady;
    }
}
