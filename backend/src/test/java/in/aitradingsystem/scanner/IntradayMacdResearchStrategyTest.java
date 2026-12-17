package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMacdResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMacdResearchStrategy strategy = new IntradayMacdResearchStrategy();

    @Test void freshBullishCrossIsDeterministic() {
        var bars = crossing();
        var context = context(bars, 60);
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, new BigDecimal("102").compareTo(candidate.referencePrice()));
        assertEquals(0, new BigDecimal("99").compareTo(candidate.suggestedStop()));
        assertEquals(0, new BigDecimal("108").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("MACD_CROSSED_ABOVE_SIGNAL",
                "MACD_LINE_ABOVE_ZERO", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
        assertSame(strategy, new StrategyRegistry(List.of(strategy)).require(strategy.name()).orElseThrow());
    }

    @Test void flatHistoryAndInsufficientWarmupAbstain() {
        assertTrue(strategy.evaluate(context(flat(60), 60)).isEmpty());
        var insufficient = flat(58);
        insufficient.add(candle(58, BigDecimal.valueOf(102)));
        assertTrue(strategy.evaluate(context(insufficient, 59)).isEmpty());
    }

    @Test void sustainedBullishTrendDoesNotRepeatSignal() {
        var bars = crossing();
        bars.add(candle(60, BigDecimal.valueOf(103)));
        assertTrue(strategy.evaluate(context(bars, 61)).isEmpty());
    }

    @Test void bearishCrossDoesNotQualify() {
        var bars = flat(59);
        bars.add(candle(59, BigDecimal.valueOf(98)));
        assertTrue(strategy.evaluate(context(bars, 60)).isEmpty());
    }

    @Test void incompleteAndStaleLatestBarAbstain() {
        var bars = crossing();
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(60 * 300L - 1), bars)).isEmpty());
        assertTrue(strategy.evaluate(context(bars, 61)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var gap = flat(60);
        gap.add(candle(60, BigDecimal.valueOf(102)));
        gap.remove(10);
        assertTrue(strategy.evaluate(context(gap, 61)).isEmpty());
        var duplicates = crossing();
        duplicates.set(10, duplicates.get(9));
        assertTrue(strategy.evaluate(context(duplicates, 60)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = crossing();
        var at = OPEN.plusSeconds(60 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
    }

    @Test void marketCloseAndZeroVolumeAbstain() {
        var close = flat(74);
        close.add(candle(74, BigDecimal.valueOf(102)));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
        var bars = crossing();
        var b = bars.getLast();
        bars.set(59, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 60)).isEmpty());
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static ArrayList<MarketCandle> crossing() {
        var result = flat(59);
        result.add(candle(59, BigDecimal.valueOf(102)));
        return result;
    }

    private static ArrayList<MarketCandle> flat(int count) {
        var result = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) result.add(candle(i, BigDecimal.valueOf(100)));
        return result;
    }

    private static MarketCandle candle(int i, BigDecimal p) {
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = crossing();
        var context = context(bars, 60);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-005",IntradayDirectionalResearchScanner.Direction.LONG,context,new BigDecimal("102"),new BigDecimal("99"),new BigDecimal("108"));
    }
}
