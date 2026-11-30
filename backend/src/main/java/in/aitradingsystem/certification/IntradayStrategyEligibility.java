package in.aitradingsystem.certification;

import java.time.Instant;
import java.util.List;

/**
 * P02-06 eligibility record for one Intraday-scope strategy.
 *
 * <p>Evaluation execution ({@code evaluationStatus}) is separate from the certification decision
 * ({@code certificationStatus}). A completed evaluation is NOT certification and alone never makes a
 * strategy executable: executability requires an explicit {@code CERTIFIED} decision plus readiness.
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
        String evaluationStatus,           // PENDING | RUNNING | COMPLETED | FAILED | CANCELLED
        String certificationStatus,        // NOT_CERTIFIED | POLICY_PENDING | DATA_BLOCKED | EVIDENCE_INSUFFICIENT | CERTIFIED | REJECTED | EXPIRED | RECERTIFICATION_REQUIRED
        String certificationPolicyVersion,
        String backtestResult,             // PASS | FAIL | BLOCKED | null  (evaluation facts, not certification)
        String oosResult,                  // PASS | FAIL | BLOCKED | null
        boolean paperReady,
        boolean liveReady,
        String blockingReasons,
        List<String> evidenceRefs,
        Instant evaluatedAt,
        Instant certifiedAt,
        String certifiedBy,
        Instant updatedAt,
        Instant certificationExpiresAt) {

    /** Executable for PAPER only with an explicit CERTIFIED decision, paper readiness and ready data. */
    public boolean executableForPaper() {
        return "CERTIFIED".equals(certificationStatus) && paperReady && "READY".equals(dataReadiness);
    }

    /** Executable for LIVE additionally requires the live-ready flag. */
    public boolean executableForLive() {
        return executableForPaper() && liveReady;
    }
}
