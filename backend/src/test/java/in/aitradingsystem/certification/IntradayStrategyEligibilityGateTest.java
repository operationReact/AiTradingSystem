package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayStrategyEligibilityGateTest {
    private IntradayStrategyEligibility of(String certStatus, String dataReadiness,
            boolean paperReady, boolean liveReady) {
        return new IntradayStrategyEligibility("strategy.STR-001", "SMA Cross", "Trend Following",
            "EQUITY", List.of("INTRADAY", "SWING"), true, "ELIGIBLE_PROPOSED", "TESTED",
            "OHLCV candles", dataReadiness, "p00-03.v1", "PASS", "PASS", certStatus,
            paperReady, liveReady, "", List.of(), null, null);
    }

    @Test void notEvaluatedIsNeverExecutable() {
        var e = of("NOT_EVALUATED", "READY", false, false);
        assertThat(e.executableForPaper()).isFalse();
        assertThat(e.executableForLive()).isFalse();
    }

    @Test void passedPaperReadyWithReadyDataIsPaperExecutableButNotLive() {
        var e = of("PASS", "READY", true, false);
        assertThat(e.executableForPaper()).isTrue();
        assertThat(e.executableForLive()).isFalse();
    }

    @Test void liveRequiresPaperExecutabilityPlusLiveFlag() {
        assertThat(of("PASS", "READY", true, true).executableForLive()).isTrue();
        // live flag without paper readiness is never live-executable
        assertThat(of("PASS", "READY", false, true).executableForLive()).isFalse();
    }

    @Test void blockedDataIsNeverExecutableEvenWhenCertified() {
        var e = of("PASS", "BLOCKED", true, true);
        assertThat(e.executableForPaper()).isFalse();
        assertThat(e.executableForLive()).isFalse();
    }
}
