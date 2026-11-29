package in.aitradingsystem.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DailyCoverageAnalyzerTest {
    private static final Instant SLOT_BASE = Instant.parse("2025-06-02T03:45:00Z");

    private final MarketSessionCalendar everyDayTrades = new MarketSessionCalendar() {
        @Override public boolean isTradingDay(LocalDate date) { return true; }
        @Override public MarketSession session(LocalDate date) {
            return new MarketSession(date, date.atTime(3, 45).atZone(ZoneOffset.UTC),
                    date.atTime(9, 0).atZone(ZoneOffset.UTC), true);
        }
        @Override public boolean isInsideCashSession(Instant instant) { return false; }
        @Override public Optional<Instant> previousExpectedCandle(Instant c, HistoricalCandleInterval i) { return Optional.empty(); }
        @Override public List<ExpectedCandleSlot> expectedSlots(LocalDate date, HistoricalCandleInterval interval) {
            return List.of(new ExpectedCandleSlot(date.atTime(3, 45).toInstant(ZoneOffset.UTC), interval));
        }
    };

    @Test
    void cleanCompleteSeriesIsReady() {
        List<MarketCandle> bars = series(new int[]{0, 1, 2, 3, 4});
        Instant asOf = SLOT_BASE.plus(Duration.ofDays(4)).plus(Duration.ofHours(6));
        DailyCoverageReport r = DailyCoverageAnalyzer.analyze(1L, "RELIANCE-EQ", "NSE", bars, everyDayTrades, asOf);

        assertEquals(5, r.barCount());
        assertEquals(0, r.missingSessions());
        assertEquals(0, r.duplicateTimestamps());
        assertFalse(r.staleVsCalendar());
        assertTrue(r.readyForResearch());
    }

    @Test
    void missingSessionIsDetected() {
        List<MarketCandle> bars = series(new int[]{0, 1, 3, 4}); // day 2 missing
        Instant asOf = SLOT_BASE.plus(Duration.ofDays(4)).plus(Duration.ofHours(6));
        DailyCoverageReport r = DailyCoverageAnalyzer.analyze(1L, "RELIANCE-EQ", "NSE", bars, everyDayTrades, asOf);

        assertEquals(5, r.expectedTradingSessions());
        assertEquals(1, r.missingSessions());
        assertTrue(r.notes().contains("MISSING_SESSIONS"));
        assertFalse(r.readyForResearch());
    }

    @Test
    void duplicateAndInvalidOhlcAreDetected() {
        List<MarketCandle> bars = new ArrayList<>(series(new int[]{0, 1, 2}));
        bars.add(candle(2, 100, 101, 99, 100, 1000)); // duplicate timestamp for day 2
        bars.add(candle(3, 100, 95, 99, 100, 1000));   // invalid: high < low
        DailyCoverageReport r = DailyCoverageAnalyzer.analyze(1L, "X", "NSE", bars, everyDayTrades,
                SLOT_BASE.plus(Duration.ofDays(3)).plus(Duration.ofHours(6)));

        assertTrue(r.duplicateTimestamps() >= 1);
        assertTrue(r.invalidOhlcBars() >= 1);
        assertFalse(r.readyForResearch());
    }

    @Test
    void staleSeriesIsFlagged() {
        List<MarketCandle> bars = series(new int[]{0, 1, 2});
        Instant asOf = SLOT_BASE.plus(Duration.ofDays(20)); // long after the last bar
        DailyCoverageReport r = DailyCoverageAnalyzer.analyze(1L, "X", "NSE", bars, everyDayTrades, asOf);

        assertTrue(r.staleVsCalendar());
        assertTrue(r.notes().contains("STALE_VS_CALENDAR"));
        assertFalse(r.readyForResearch());
    }

    @Test
    void emptySeriesIsNotReady() {
        DailyCoverageReport r = DailyCoverageAnalyzer.analyze(1L, "X", "NSE", List.of(), everyDayTrades, Instant.now());
        assertEquals(0, r.barCount());
        assertTrue(r.notes().contains("NO_CANDLES"));
        assertFalse(r.readyForResearch());
    }

    private List<MarketCandle> series(int[] dayOffsets) {
        List<MarketCandle> bars = new ArrayList<>();
        for (int d : dayOffsets) bars.add(candle(d, 100, 101, 99, 100, 1000));
        return bars;
    }

    private static MarketCandle candle(int day, double o, double h, double l, double c, long vol) {
        Instant t = SLOT_BASE.plus(Duration.ofDays(day));
        return new MarketCandle(day + 1L, 1L, "NSE", "RELIANCE-EQ", "2885",
                UUID.fromString("00000000-0000-0000-0000-000000000001"), "ONE_DAY", t,
                bd(o), bd(h), bd(l), bd(c), vol, "TEST_FIXTURE", t);
    }

    private static BigDecimal bd(double v) {
        return new BigDecimal(Double.toString(v));
    }
}
