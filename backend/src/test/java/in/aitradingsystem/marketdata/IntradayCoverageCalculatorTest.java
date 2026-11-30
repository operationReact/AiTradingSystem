package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IntradayCoverageCalculatorTest {
    private static final LocalDate D1 = LocalDate.of(2026, 11, 16);
    private static final LocalDate D2 = LocalDate.of(2026, 11, 17);
    private static final LocalDate D3 = LocalDate.of(2026, 11, 18);

    @Test void derivesMissingCompleteAndEligibleFromActualPresentCounts() {
        var expected = Map.of(D1, 75, D2, 75, D3, 75);
        // D1 complete, D2 partial (missing 5), D3 absent entirely.
        var present = Map.of(D1, 75, D2, 70);
        var cov = IntradayCoverageCalculator.coverage("FIVE_MINUTE", expected, present);

        assertThat(cov.sessions()).hasSize(3);
        assertThat(cov.requestedSessions()).isEqualTo(3);
        assertThat(cov.completeSessions()).isEqualTo(1);
        assertThat(cov.eligibleSessions()).isEqualTo(1);
        assertThat(cov.expectedTotal()).isEqualTo(225);
        assertThat(cov.presentTotal()).isEqualTo(145); // 75 + 70 + 0
        assertThat(cov.missingTotal()).isEqualTo(80);   // 0 + 5 + 75
        assertThat(cov.coveragePercent()).isEqualTo(64.44);

        var d3 = cov.sessions().stream().filter(s -> s.date().equals(D3)).findFirst().orElseThrow();
        assertThat(d3.present()).isZero();
        assertThat(d3.missing()).isEqualTo(75);
        assertThat(d3.complete()).isFalse();
        assertThat(d3.duplicate()).isZero();
    }

    @Test void presentBeyondExpectedIsFlaggedAnomalousAndNotEligible() {
        var cov = IntradayCoverageCalculator.coverage("ONE_HOUR",
                Map.of(D1, 7), Map.of(D1, 9));
        var only = cov.sessions().getFirst();
        assertThat(only.anomalous()).isTrue();
        assertThat(only.complete()).isFalse();
        assertThat(only.eligible()).isFalse();
        assertThat(cov.anomalousSessions()).isEqualTo(1);
        // presentTotal is clamped to expected so coverage never exceeds 100%.
        assertThat(cov.coveragePercent()).isEqualTo(100.0);
    }

    @Test void nonTradingDaysWithZeroExpectedAreExcludedFromRequestedSessions() {
        var cov = IntradayCoverageCalculator.coverage("FIVE_MINUTE",
                Map.of(D1, 75, D2, 0), Map.of(D1, 75));
        assertThat(cov.requestedSessions()).isEqualTo(1);
        assertThat(cov.sessions()).singleElement()
                .satisfies(s -> assertThat(s.date()).isEqualTo(D1));
    }

    @Test void exactSlotQualityExcludesZeroVolumeAndUnexpectedTimestamps() {
        var clean = new IntradayCoverageCalculator.SlotQuality(0, 0, 0).add(true, true);
        var invalid = clean.add(true, false).add(false, true);
        var cov = IntradayCoverageCalculator.qualifiedCoverage("FIVE_MINUTE",
                Map.of(D1, 2), Map.of(D1, invalid));
        var session = cov.sessions().getFirst();
        assertThat(session.present()).isEqualTo(1);
        assertThat(session.missing()).isEqualTo(1);
        assertThat(session.zeroVolume()).isEqualTo(1);
        assertThat(session.offCalendar()).isEqualTo(1);
        assertThat(session.anomalous()).isTrue();
        assertThat(session.eligible()).isFalse();
        var complete = IntradayCoverageCalculator.qualifiedCoverage("FIVE_MINUTE",
                Map.of(D1, 2), Map.of(D1, clean.add(true, true)));
        assertThat(complete.eligibleSessions()).isEqualTo(1);
    }

    @Test void snapshotIdIsDeterministicAndSensitiveToAnyChange() {
        var cov = IntradayCoverageCalculator.coverage("FIVE_MINUTE", Map.of(D1, 75), Map.of(D1, 75));
        var keyA = new IntradayCoverageCalculator.InstrumentIntervalKey("2885", "FIVE_MINUTE", cov);
        var keyB = new IntradayCoverageCalculator.InstrumentIntervalKey("11536", "FIVE_MINUTE", cov);

        String id1 = IntradayCoverageCalculator.eligibleSnapshotId("2026-11-16/2026-11-18", List.of(keyA, keyB));
        // Key order must not change the id.
        String id2 = IntradayCoverageCalculator.eligibleSnapshotId("2026-11-16/2026-11-18", List.of(keyB, keyA));
        assertThat(id1).isEqualTo(id2).hasSize(64).matches("[0-9a-f]{64}");

        var changed = IntradayCoverageCalculator.coverage("FIVE_MINUTE", Map.of(D1, 75), Map.of(D1, 74));
        var keyAChanged = new IntradayCoverageCalculator.InstrumentIntervalKey("2885", "FIVE_MINUTE", changed);
        String id3 = IntradayCoverageCalculator.eligibleSnapshotId("2026-11-16/2026-11-18",
                List.of(keyAChanged, keyB));
        assertThat(id3).isNotEqualTo(id1);
    }
}
