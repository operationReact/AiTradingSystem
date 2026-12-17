package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayIchimokuResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayIchimokuResearchStrategy strategy = new IntradayIchimokuResearchStrategy();

    @Test void freshBullishCrossIsDeterministic() {
        var bars = crossing();
        var context = context(bars, 40);
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, new BigDecimal("104").compareTo(candidate.referencePrice()));
        assertEquals(0, new BigDecimal("102").compareTo(candidate.suggestedStop()));
        assertEquals(0, new BigDecimal("108").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("CLOSE_CROSSED_ABOVE_ICHIMOKU_CLOUD",
                "DISPLACED_CLOUD_CAUSAL", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
        assertSame(strategy, new StrategyRegistry(List.of(strategy)).require(strategy.name()).orElseThrow());
    }

    @Test void flatHistoryAndInsufficientWarmupAbstain() {
        assertTrue(strategy.evaluate(context(flat(40), 40)).isEmpty());
        var insufficient = flat(38);
        insufficient.add(candle(38, BigDecimal.valueOf(104)));
        assertTrue(strategy.evaluate(context(insufficient, 39)).isEmpty());
    }

    @Test void sustainedBullishTrendDoesNotRepeatSignal() {
        var bars = crossing();
        bars.add(candle(40, BigDecimal.valueOf(105)));
        assertTrue(strategy.evaluate(context(bars, 41)).isEmpty());
    }

    @Test void bearishCrossDoesNotQualify() {
        var bars = flat(39);
        bars.add(candle(39, BigDecimal.valueOf(98)));
        assertTrue(strategy.evaluate(context(bars, 40)).isEmpty());
    }

    @Test void incompleteAndStaleLatestBarAbstain() {
        var bars = crossing();
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(40 * 300L - 1), bars)).isEmpty());
        assertTrue(strategy.evaluate(context(bars, 41)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var gap = flat(40);
        gap.add(candle(40, BigDecimal.valueOf(104)));
        gap.remove(10);
        assertTrue(strategy.evaluate(context(gap, 41)).isEmpty());
        var duplicates = crossing();
        duplicates.set(10, duplicates.get(9));
        assertTrue(strategy.evaluate(context(duplicates, 40)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = crossing();
        var at = OPEN.plusSeconds(40 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
    }

    @Test void marketCloseAndZeroVolumeAbstain() {
        var close = flat(74);
        close.add(candle(74, BigDecimal.valueOf(104)));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
        var bars = crossing();
        var b = bars.getLast();
        bars.set(39, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 40)).isEmpty());
    }

    @Test void displayedCloudIgnoresPricesAfterItsSourceCutoff() {
        var bars = crossing();
        double original = IntradayIchimokuResearchStrategy.cloudTop(bars, 39);
        // t=39 uses source through index 26, not the currently displayed bars.
        bars.set(27, candle(27, BigDecimal.valueOf(1000)));
        assertEquals(original, IntradayIchimokuResearchStrategy.cloudTop(bars, 39), 0.0);
        bars.set(26, candle(26, BigDecimal.valueOf(1000)));
        assertTrue(IntradayIchimokuResearchStrategy.cloudTop(bars, 39) > original);
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static ArrayList<MarketCandle> crossing() {
        var result = flat(39);
        result.add(candle(39, BigDecimal.valueOf(104)));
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
        var context = context(bars, 40);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-006",IntradayDirectionalResearchScanner.Direction.LONG,context,new BigDecimal("104"),new BigDecimal("102"),new BigDecimal("108"));
    }
}
