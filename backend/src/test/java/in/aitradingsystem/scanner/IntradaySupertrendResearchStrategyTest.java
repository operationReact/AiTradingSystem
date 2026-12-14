package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradaySupertrendResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradaySupertrendResearchStrategy strategy = new IntradaySupertrendResearchStrategy();

    @Test void bullishFlipProducesDeterministicResearchCandidate() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        var context = context(bars, 41);
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(132.5).compareTo(candidate.referencePrice()));
        assertTrue(candidate.suggestedStop().signum() > 0);
        assertTrue(candidate.suggestedStop().compareTo(candidate.referencePrice()) < 0);
        var risk = candidate.referencePrice().subtract(candidate.suggestedStop());
        assertEquals(0, risk.multiply(BigDecimal.TWO).compareTo(
                candidate.suggestedTarget().subtract(candidate.referencePrice())));
        assertTrue(candidate.reasons().contains("RESEARCH_CANDIDATE_ONLY"));
        assertFalse(strategy.descriptor().shortCapable());
        assertSame(strategy, new StrategyRegistry(List.of(strategy)).require(strategy.name()).orElseThrow());
    }

    @Test void downtrendAndInsufficientWarmupAbstain() {
        assertTrue(strategy.evaluate(context(falling(40), 40)).isEmpty());
        assertTrue(strategy.evaluate(context(falling(39), 39)).isEmpty());
    }

    @Test void sustainedUptrendDoesNotRepeatSignal() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        bars.add(candle(41, BigDecimal.valueOf(134)));
        assertTrue(strategy.evaluate(context(bars, 42)).isEmpty());
    }

    @Test void incompleteAndStaleLatestCandleAbstain() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(41 * 300L - 1), bars)).isEmpty());
        assertTrue(strategy.evaluate(context(bars, 42)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        bars.remove(10);
        assertTrue(strategy.evaluate(context(bars, 41)).isEmpty());
        var duplicates = falling(40);
        duplicates.add(candle(40, BigDecimal.valueOf(132.5)));
        duplicates.set(10, duplicates.get(9));
        assertTrue(strategy.evaluate(context(duplicates, 41)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        var at = OPEN.plusSeconds(41 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
    }

    @Test void closeAndZeroVolumeAbstain() {
        assertTrue(strategy.evaluate(context(falling(75), 75)).isEmpty());
        var bars = falling(40);
        var b = candle(40, BigDecimal.valueOf(132.5));
        bars.add(new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 41)).isEmpty());
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsedBars) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsedBars * 300L), bars);
    }

    private static ArrayList<MarketCandle> falling(int count) {
        var result = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) result.add(candle(i, BigDecimal.valueOf(200 - 2.5 * i)));
        return result;
    }

    private static MarketCandle candle(int i, BigDecimal p) {
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = falling(40);
        bars.add(candle(40, BigDecimal.valueOf(132.5)));
        var context = context(bars, 41);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-003",IntradayDirectionalResearchScanner.Direction.LONG,context,BigDecimal.valueOf(132.5),BigDecimal.valueOf(113.75),BigDecimal.valueOf(170));
    }
}
