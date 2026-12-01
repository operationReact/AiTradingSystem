package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class IntradayStrategyEligibilityGateTest {
    private static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z");

    private IntradayStrategyEligibility of(String certStatus, String dataReadiness,
            boolean paperReady, boolean liveReady) {
        return of(certStatus, dataReadiness, paperReady, liveReady, NOW.plusSeconds(60));
    }

    private IntradayStrategyEligibility of(String certStatus, String dataReadiness,
            boolean paperReady, boolean liveReady, Instant expiry) {
        return new IntradayStrategyEligibility("strategy.STR-001", "SMA Cross", "Trend Following",
            "EQUITY", List.of("INTRADAY", "SWING"), true, "ELIGIBLE_PROPOSED", "TESTED",
            "OHLCV candles", dataReadiness, "COMPLETED", certStatus, "p00-03.v1", "PASS", "PASS",
            paperReady, liveReady, "", List.of(), null, null, null, null, expiry);
    }

    @Test void completedEvaluationAwaitingPolicyIsNeverExecutable() {
        // POLICY_PENDING = evaluated with evidence, NOT certified -> not executable.
        var e = of("POLICY_PENDING", "READY", false, false);
        assertThat(e.executableForPaper(NOW)).isFalse();
        assertThat(e.executableForLive(NOW)).isFalse();
    }

    @Test void onlyCertifiedWithPaperReadyAndReadyDataIsPaperExecutable() {
        assertThat(of("CERTIFIED", "READY", true, false).executableForPaper(NOW)).isTrue();
        assertThat(of("CERTIFIED", "READY", true, false).executableForLive(NOW)).isFalse();
        // Certified but not paper-ready -> not executable.
        assertThat(of("CERTIFIED", "READY", false, false).executableForPaper(NOW)).isFalse();
    }

    @Test void liveRequiresCertifiedPaperExecutabilityPlusLiveFlag() {
        assertThat(of("CERTIFIED", "READY", true, true).executableForLive(NOW)).isTrue();
        assertThat(of("CERTIFIED", "READY", false, true).executableForLive(NOW)).isFalse();
    }

    @Test void blockedDataIsNeverExecutableEvenWhenCertified() {
        var e = of("CERTIFIED", "BLOCKED", true, true);
        assertThat(e.executableForPaper(NOW)).isFalse();
        assertThat(e.executableForLive(NOW)).isFalse();
    }

    @Test void expiryIsInclusiveAndMissingExpiryFailsClosedWithoutChangingRecordedStatus() {
        for (Instant expiry : java.util.Arrays.asList(null, NOW.minusSeconds(1), NOW)) {
            var e = of("CERTIFIED", "READY", true, true, expiry);
            assertThat(e.effectiveCertificationStatus(NOW)).isEqualTo("EXPIRED");
            assertThat(e.certificationStatus()).isEqualTo("CERTIFIED");
            assertThat(e.executableForPaper(NOW)).isFalse();
            assertThat(e.executableForLive(NOW)).isFalse();
        }
    }

    @Test void countersExcludeExpiredAndDataBlockedReadiness() {
        var current = of("CERTIFIED", "READY", true, true);
        var expired = of("CERTIFIED", "READY", true, true, NOW);
        var blocked = of("CERTIFIED", "BLOCKED", true, true);
        var pending = of("POLICY_PENDING", "READY", false, false);
        var summary = IntradayStrategyEligibilityService.summarize(
            List.of(current, expired, blocked, pending), NOW);
        assertThat(summary.certified()).isEqualTo(2);
        assertThat(summary.paperReady()).isEqualTo(1);
        assertThat(summary.liveReady()).isEqualTo(1);
    }

    @Test void nonCertifiedStatesAreNeverExecutable() {
        for (String s : List.of("NOT_CERTIFIED", "DATA_BLOCKED", "EVIDENCE_INSUFFICIENT",
                "REJECTED", "EXPIRED", "RECERTIFICATION_REQUIRED")) {
            assertThat(of(s, "READY", true, true).executableForPaper(NOW)).isFalse();
        }
    }
}
