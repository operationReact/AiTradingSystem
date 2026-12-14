package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayDonchianResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayDonchianResearchStrategy strategy = new IntradayDonchianResearchStrategy();

    @Test void freshBreakoutProducesDeterministicResearchCandidate() {
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        var context = context(bars, 51);
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(104).compareTo(candidate.referencePrice()));
        assertTrue(candidate.suggestedStop().signum() > 0);
        assertTrue(candidate.suggestedStop().compareTo(candidate.referencePrice()) < 0);
        var risk = candidate.referencePrice().subtract(candidate.suggestedStop());
        assertEquals(0, risk.multiply(BigDecimal.TWO).compareTo(
                candidate.suggestedTarget().subtract(candidate.referencePrice())));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_CLOSE_ABOVE_PRIOR_20_BAR_HIGH", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
        assertSame(strategy, new StrategyRegistry(List.of(strategy)).require(strategy.name()).orElseThrow());
    }

    @Test void flatHistoryAndInsufficientWarmupAbstain() {
        assertTrue(strategy.evaluate(context(flat(51), 51)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(50), 50)).isEmpty());
    }

    @Test void sustainedUptrendDoesNotRepeatSignal() {
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        bars.add(candle(51, BigDecimal.valueOf(107)));
        assertTrue(strategy.evaluate(context(bars, 52)).isEmpty());
    }

    @Test void incompleteAndStaleLatestCandleAbstain() {
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(51 * 300L - 1), bars)).isEmpty());
        assertTrue(strategy.evaluate(context(bars, 52)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = flat(51);
        bars.add(candle(51, BigDecimal.valueOf(104)));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 52)).isEmpty());
        var duplicates = flat(50);
        duplicates.add(candle(50, BigDecimal.valueOf(104)));
        duplicates.set(5, duplicates.get(4));
        assertTrue(strategy.evaluate(context(duplicates, 51)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        var at = OPEN.plusSeconds(51 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
    }

    @Test void closeAndZeroVolumeAbstain() {
        assertTrue(strategy.evaluate(context(flat(75), 75)).isEmpty());
        var bars = flat(50);
        var b = candle(50, BigDecimal.valueOf(104));
        bars.add(new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 51)).isEmpty());
    }

    @Test void earlierSessionDoesNotChangeSessionSeed() {
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        var expected = strategy.evaluate(context(bars, 51)).orElseThrow();
        var first = bars.getFirst();
        var priorTime = OPEN.minusSeconds(86400);
        bars.addFirst(new MarketCandle(100L, first.instrumentId(), first.exchange(), first.tradingSymbol(),
                first.symbolToken(), first.catalogueVersion(), first.interval(), priorTime,
                BigDecimal.valueOf(200), BigDecimal.valueOf(201), BigDecimal.valueOf(199),
                BigDecimal.valueOf(200), 1000, "TEST_FIXTURE", priorTime.plusSeconds(300)));
        assertEquals(expected, strategy.evaluate(context(bars, 51)).orElseThrow());
    }

    @Test void closeMustExceedPriorChannelAndTrendFilter() {
        var equal = flat(50);
        equal.add(candle(50, BigDecimal.valueOf(101)));
        assertTrue(strategy.evaluate(context(equal, 51)).isEmpty());
        var belowTrend = flat(50);
        for (int i = 0; i < 29; i++) belowTrend.set(i, candle(i, BigDecimal.valueOf(200)));
        belowTrend.add(candle(50, BigDecimal.valueOf(104)));
        assertTrue(strategy.evaluate(context(belowTrend, 51)).isEmpty());
    }

    @Test void currentHighIsExcludedFromBreakoutChannel() {
        var bars = flat(50);
        var b = candle(50, BigDecimal.valueOf(104));
        bars.add(new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                BigDecimal.valueOf(130), b.low(), b.close(), b.volume(), b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 51)).isPresent());
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsedBars) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsedBars * 300L), bars);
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
        var bars = flat(50);
        bars.add(candle(50, BigDecimal.valueOf(104)));
        var context = context(bars, 51);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-008",IntradayDirectionalResearchScanner.Direction.LONG,context,BigDecimal.valueOf(104),BigDecimal.valueOf(99),BigDecimal.valueOf(114));
    }
}
