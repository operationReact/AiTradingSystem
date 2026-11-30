package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayStrategyEligibilityGateTest {
    private IntradayStrategyEligibility of(String certStatus, String dataReadiness,
            boolean paperReady, boolean liveReady) {
        return new IntradayStrategyEligibility("strategy.STR-001", "SMA Cross", "Trend Following",
            "EQUITY", List.of("INTRADAY", "SWING"), true, "ELIGIBLE_PROPOSED", "TESTED",
            "OHLCV candles", dataReadiness, "COMPLETED", certStatus, "p00-03.v1", "PASS", "PASS",
            paperReady, liveReady, "", List.of(), null, null, null, null, null);
    }

    @Test void completedEvaluationAwaitingPolicyIsNeverExecutable() {
        // POLICY_PENDING = evaluated with evidence, NOT certified -> not executable.
        var e = of("POLICY_PENDING", "READY", false, false);
        assertThat(e.executableForPaper()).isFalse();
        assertThat(e.executableForLive()).isFalse();
    }

    @Test void onlyCertifiedWithPaperReadyAndReadyDataIsPaperExecutable() {
        assertThat(of("CERTIFIED", "READY", true, false).executableForPaper()).isTrue();
        assertThat(of("CERTIFIED", "READY", true, false).executableForLive()).isFalse();
        // Certified but not paper-ready -> not executable.
        assertThat(of("CERTIFIED", "READY", false, false).executableForPaper()).isFalse();
    }

    @Test void liveRequiresCertifiedPaperExecutabilityPlusLiveFlag() {
        assertThat(of("CERTIFIED", "READY", true, true).executableForLive()).isTrue();
        assertThat(of("CERTIFIED", "READY", false, true).executableForLive()).isFalse();
    }

    @Test void blockedDataIsNeverExecutableEvenWhenCertified() {
        var e = of("CERTIFIED", "BLOCKED", true, true);
        assertThat(e.executableForPaper()).isFalse();
        assertThat(e.executableForLive()).isFalse();
    }

    @Test void nonCertifiedStatesAreNeverExecutable() {
        for (String s : List.of("NOT_CERTIFIED", "DATA_BLOCKED", "EVIDENCE_INSUFFICIENT",
                "REJECTED", "EXPIRED", "RECERTIFICATION_REQUIRED")) {
            assertThat(of(s, "READY", true, true).executableForPaper()).isFalse();
        }
    }
}
