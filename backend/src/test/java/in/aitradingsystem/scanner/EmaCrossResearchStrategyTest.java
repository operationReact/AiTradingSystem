package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmaCrossResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final EmaCrossResearchStrategy strategy = new EmaCrossResearchStrategy();

    @Test void freshCrossIsDeterministicAndResearchOnly() {
        var bars = bars(35, true);
        var context = context(bars, OPEN.plusSeconds(35 * 300L));
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(EmaCrossResearchStrategy.NAME, candidate.strategy());
        assertEquals(0, new BigDecimal("102").compareTo(candidate.referencePrice()));
        assertEquals(0, new BigDecimal("99").compareTo(candidate.suggestedStop()));
        assertEquals(0, new BigDecimal("108").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().contains("RESEARCH_CANDIDATE_ONLY"));
        assertFalse(strategy.descriptor().shortCapable());
        var registry = new StrategyRegistry(List.of(strategy));
        assertSame(strategy, registry.require(strategy.name()).orElseThrow());
    }

    @Test void noCrossOrInsufficientWarmupAbstains() {
        assertTrue(strategy.evaluate(context(bars(35, false), OPEN.plusSeconds(35 * 300L))).isEmpty());
        assertTrue(strategy.evaluate(context(bars(34, true), OPEN.plusSeconds(34 * 300L))).isEmpty());
    }

    @Test void ongoingBullishTrendIsNotAnotherSignal() {
        var bars = bars(35, true);
        bars.add(candle(35, "103"));
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(36 * 300L))).isEmpty());
    }

    @Test void incompleteOrStaleLatestBarAbstains() {
        var bars = bars(35, true);
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(35 * 300L - 1))).isEmpty());
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(36 * 300L))).isEmpty());
    }

    @Test void missingOrDuplicateSessionBarAbstains() {
        var gap = bars(36, true);
        gap.remove(12);
        assertTrue(strategy.evaluate(context(gap, OPEN.plusSeconds(36 * 300L))).isEmpty());
        var duplicate = bars(35, true);
        duplicate.set(12, duplicate.get(11));
        assertTrue(strategy.evaluate(context(duplicate, OPEN.plusSeconds(35 * 300L))).isEmpty());
    }

    @Test void unsupportedVenueOrIntervalAbstains() {
        var bars = bars(35, true);
        var cutoff = OPEN.plusSeconds(35 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", cutoff, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", cutoff, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", cutoff, bars)).isEmpty());
    }

    @Test void marketCloseAndZeroVolumeAbstain() {
        assertTrue(strategy.evaluate(context(bars(75, true), OPEN.plusSeconds(75 * 300L))).isEmpty());
        var bars = bars(35, true);
        var b = bars.getLast();
        bars.set(34, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(35 * 300L))).isEmpty());
    }

    private static ScanContext context(List<MarketCandle> bars, Instant cutoff) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", cutoff, bars);
    }

    private static ArrayList<MarketCandle> bars(int count, boolean cross) {
        var result = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) result.add(candle(i, cross && i == count - 1 ? "102" : "100"));
        return result;
    }

    private static MarketCandle candle(int i, String price) {
        var p = new BigDecimal(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = bars(35, true);
        var context = context(bars, OPEN.plusSeconds(35 * 300L));
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-002",IntradayDirectionalResearchScanner.Direction.LONG,context,new BigDecimal("102"),new BigDecimal("99"),new BigDecimal("108"));
    }
}
