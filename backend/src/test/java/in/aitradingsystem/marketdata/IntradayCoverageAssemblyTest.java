package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.marketdata.IntradayCoverageService.InstrumentSource;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IntradayCoverageAssemblyTest {
    private static final LocalDate FROM = LocalDate.of(2026, 11, 16);
    private static final LocalDate TO = LocalDate.of(2026, 11, 17);
    private static final Instant AT = Instant.parse("2026-11-18T10:00:00Z");

    // Two trading sessions expected per interval.
    private final Map<String, Map<LocalDate, Integer>> expected = Map.of(
            "FIVE_MINUTE", Map.of(FROM, 75, TO, 75),
            "ONE_HOUR", Map.of(FROM, 7, TO, 7));

    private InstrumentSource resolved(String symbol, String token,
            Map<LocalDate, Integer> fivePresent, Map<LocalDate, Integer> hourPresent, String lastCandle) {
        return new InstrumentSource(symbol, 1L, token, true,
                Map.of("FIVE_MINUTE", fivePresent, "ONE_HOUR", hourPresent),
                Map.of("FIVE_MINUTE", "SUCCEEDED"), lastCandle, List.of());
    }

    @Test void classifiesFullyPartiallyCoveredMissingAndUnresolved() {
        var fully = resolved("RELIANCE-EQ", "2885",
                Map.of(FROM, 75, TO, 75), Map.of(FROM, 7, TO, 7), "2026-11-17T10:00:00Z");
        var partial = resolved("TCS-EQ", "11536",
                Map.of(FROM, 75, TO, 70), Map.of(FROM, 7, TO, 7), "2026-11-17T10:00:00Z");
        var missing = resolved("INFY-EQ", "1594",
                Map.of(), Map.of(), null);
        var unresolved = new InstrumentSource("DELISTED-EQ", null, null, false,
                Map.of(), Map.of(), null, List.of());

        var report = IntradayCoverageService.assemble(FROM, TO, AT, expected,
                List.of(fully, partial, missing, unresolved));

        assertThat(report.targetInstrumentCount()).isEqualTo(4);
        assertThat(report.resolvedInstrumentCount()).isEqualTo(3);
        assertThat(report.unresolvedSymbols()).containsExactly("DELISTED-EQ");
        assertThat(report.fullyCoveredInstruments()).isEqualTo(1);
        assertThat(report.partiallyCoveredInstruments()).isEqualTo(1);
        assertThat(report.missingInstruments()).isEqualTo(1);

        // 4 requested sessions per resolved instrument (2 intervals x 2 sessions) x 3 resolved = 12.
        assertThat(report.requestedSessions()).isEqualTo(12);
        // fully: 4 eligible; partial: 3 eligible (one 5m session short); missing: 0 -> 7.
        assertThat(report.eligibleSessions()).isEqualTo(7);
        assertThat(report.eligibleSnapshotId()).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test void unresolvedInstrumentIsRecordedNotSilentlyDropped() {
        var unresolved = new InstrumentSource("GONE-EQ", null, null, false,
                Map.of(), Map.of(), null, List.of());
        var report = IntradayCoverageService.assemble(FROM, TO, AT, expected, List.of(unresolved));
        assertThat(report.instruments()).singleElement()
                .satisfies(dto -> {
                    assertThat(dto.resolution()).isEqualTo("UNRESOLVED");
                    assertThat(dto.symbol()).isEqualTo("GONE-EQ");
                    assertThat(dto.intervals()).isEmpty();
                });
        assertThat(report.missingInstruments()).isZero();
        assertThat(report.fullyCoveredInstruments()).isZero();
    }

    @Test void snapshotIdChangesWhenPresentCountsChange() {
        var a = resolved("RELIANCE-EQ", "2885",
                Map.of(FROM, 75, TO, 75), Map.of(FROM, 7, TO, 7), "2026-11-17T10:00:00Z");
        var b = resolved("RELIANCE-EQ", "2885",
                Map.of(FROM, 75, TO, 74), Map.of(FROM, 7, TO, 7), "2026-11-17T10:00:00Z");
        var idA = IntradayCoverageService.assemble(FROM, TO, AT, expected, List.of(a)).eligibleSnapshotId();
        var idB = IntradayCoverageService.assemble(FROM, TO, AT, expected, List.of(b)).eligibleSnapshotId();
        assertThat(idA).isNotEqualTo(idB);
    }
}
