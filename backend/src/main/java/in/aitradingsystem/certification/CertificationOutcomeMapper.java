package in.aitradingsystem.certification;

/**
 * Pure mapping from backtest/OOS execution facts to an EVALUATION outcome. Side-effect free.
 *
 * <p>Separation of concerns (per P00-03): this maps only what the evaluation did. It NEVER returns
 * {@code CERTIFIED} — certification is a separate, versioned owner/operator decision. A fully
 * completed, sufficiently-covered evaluation yields {@code POLICY_PENDING} (evaluated with evidence,
 * awaiting a certification decision), not an executable state. Data/implementation problems yield
 * {@code DATA_BLOCKED}; insufficient evidence yields {@code EVIDENCE_INSUFFICIENT}. No profitability
 * threshold is invented.
 */
public final class CertificationOutcomeMapper {
    private CertificationOutcomeMapper() {}

    public record Outcome(String evaluationStatus, String certificationStatus, String backtestResult,
                          String oosResult, String failureCode) {}

    public static Outcome evaluate(boolean backtestRan, String backtestFailureCode, int eligibleSessions,
            boolean oosRan, String oosFailureCode, int minSessions) {
        if (!backtestRan) {
            return new Outcome("FAILED", "DATA_BLOCKED", "BLOCKED", null,
                    code(backtestFailureCode, "BACKTEST_DID_NOT_RUN"));
        }
        if (eligibleSessions < minSessions) {
            return new Outcome("COMPLETED", "EVIDENCE_INSUFFICIENT", "PASS", null,
                    "COVERAGE_BELOW_MINIMUM_SESSIONS");
        }
        if (!oosRan) {
            return new Outcome("COMPLETED", "EVIDENCE_INSUFFICIENT", "PASS", "BLOCKED",
                    code(oosFailureCode, "OOS_DID_NOT_RUN"));
        }
        // Fully evaluated with evidence — awaiting a certification decision, NOT executable.
        return new Outcome("COMPLETED", "POLICY_PENDING", "PASS", "PASS", null);
    }

    private static String code(String code, String fallback) {
        return code != null && code.matches("[A-Z0-9_]{1,80}") ? code : fallback;
    }
}
