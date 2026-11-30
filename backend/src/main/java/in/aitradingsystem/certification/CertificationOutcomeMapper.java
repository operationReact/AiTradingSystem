package in.aitradingsystem.certification;

/**
 * Pure mapping from backtest/OOS execution facts to a certification disposition. Side-effect free.
 *
 * <p>Honest semantics: a completed evaluation with sufficient coverage is {@code PASS} ("evaluated with
 * evidence"), NOT a profitability claim. Data or implementation problems are {@code BLOCKED} with the
 * exact upstream code. No {@code FAIL} is emitted, because P00-03 has not frozen any profitability
 * threshold; inventing one would be fabrication. {@code FAIL} remains reserved for a future approved
 * protocol gate.
 */
public final class CertificationOutcomeMapper {
    private CertificationOutcomeMapper() {}

    public record Outcome(String certificationStatus, String backtestResult, String oosResult,
                          String failureCode) {}

    /**
     * @param backtestRan whether the backtest completed without a BacktestException.
     * @param backtestFailureCode the BacktestException code when it did not run (else null).
     * @param sessions distinct trading sessions covered by the backtest.
     * @param oosRan whether walk-forward/OOS completed.
     * @param oosFailureCode the OOS failure code when it did not run (else null).
     * @param minSessions the certification minimum (from the backtest engine's constant).
     */
    public static Outcome evaluate(boolean backtestRan, String backtestFailureCode, int sessions,
            boolean oosRan, String oosFailureCode, int minSessions) {
        if (!backtestRan) {
            return new Outcome("BLOCKED", "BLOCKED", null,
                    code(backtestFailureCode, "BACKTEST_DID_NOT_RUN"));
        }
        if (sessions < minSessions) {
            return new Outcome("BLOCKED", "PASS", null, "COVERAGE_BELOW_MINIMUM_SESSIONS");
        }
        if (!oosRan) {
            return new Outcome("BLOCKED", "PASS", "BLOCKED", code(oosFailureCode, "OOS_DID_NOT_RUN"));
        }
        return new Outcome("PASS", "PASS", "PASS", null);
    }

    private static String code(String code, String fallback) {
        return code != null && code.matches("[A-Z0-9_]{1,80}") ? code : fallback;
    }
}
