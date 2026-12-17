package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayAnchoredVwapResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayAnchoredVwapResearchStrategy strategy = new IntradayAnchoredVwapResearchStrategy();

    @Test void freshRisingVwapCrossProducesDeterministicCandidate() {
        var bars = signal();
        var ctx = context(bars, 21);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, new BigDecimal("104").compareTo(candidate.referencePrice()));
        assertEquals(0, new BigDecimal("100.36").compareTo(candidate.suggestedStop()));
        assertEquals(0, new BigDecimal("111.28").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_CLOSE_ABOVE_SESSION_ANCHORED_VWAP",
                "RISING_ANCHORED_VWAP", "PRIOR_VOLUME_CONFIRMED", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void vwapUsesVolumeWeightsAndOnlyDataThroughCutoff() {
        var bars = List.of(candle(0, 100, 1000), candle(1, 110, 3000), candle(2, 500, 9000));
        assertEquals(0, new BigDecimal("107.5").compareTo(
                IntradayAnchoredVwapResearchStrategy.anchoredVwap(bars, 1)));
    }

    @Test void anchorIncludesFirstBarBeyondRollingTwenty() {
        var bars = flat(25);
        bars.set(0, candle(0, 80, 1000));
        assertEquals(0, new BigDecimal("99.2").compareTo(
                IntradayAnchoredVwapResearchStrategy.anchoredVwap(bars, 24)));
    }

    @Test void lowVolumeBreakoutAndBearishMoveAbstain() {
        var lowVolume = flat(20);
        lowVolume.add(candle(20, 104, 999));
        assertTrue(strategy.evaluate(context(lowVolume, 21)).isEmpty());
        var bearish = flat(20);
        bearish.add(candle(20, 96, 2000));
        assertTrue(strategy.evaluate(context(bearish, 21)).isEmpty());
    }

    @Test void flatHistoryAndInsufficientWarmupAbstain() {
        assertTrue(strategy.evaluate(context(flat(21), 21)).isEmpty());
        var shortBars = flat(19);
        shortBars.add(candle(19, 104, 2000));
        assertTrue(strategy.evaluate(context(shortBars, 20)).isEmpty());
    }

    @Test void sustainedTrendDoesNotRepeatSignal() {
        var bars = signal();
        bars.add(candle(21, 105, 2000));
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
    }

    @Test void staleAndIncompleteLatestCandleAbstain() {
        var bars = signal();
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(21 * 300L - 1), bars)).isEmpty());
    }

    @Test void missingOpeningBarAndDuplicateBarAbstain() {
        var bars = flat(21);
        bars.add(candle(21, 104, 2000));
        bars.removeFirst();
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
        var duplicate = signal();
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 21)).isEmpty());
    }

    @Test void previousSessionDoesNotChangeAnchor() {
        var bars = signal();
        var expected = strategy.evaluate(context(bars, 21)).orElseThrow();
        var b = candle(0, 500, 100000);
        var earlier = OPEN.minusSeconds(86400);
        bars.addFirst(new MarketCandle(100L, b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), earlier, b.open(), b.high(),
                b.low(), b.close(), b.volume(), b.source(), earlier.plusSeconds(300)));
        assertEquals(expected, strategy.evaluate(context(bars, 21)).orElseThrow());
    }

    @Test void invalidVenueIntervalAndInstrumentAbstain() {
        var bars = signal();
        var at = OPEN.plusSeconds(21 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = signal();
        bars.set(0, candle(0, 100, 0));
        assertTrue(strategy.evaluate(context(bars, 21)).isEmpty());
        var close = flat(74);
        close.add(candle(74, 104, 2000));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
    }

    private static ArrayList<MarketCandle> signal() {
        var bars = flat(20);
        bars.add(candle(20, 104, 2000));
        return bars;
    }

    private static ArrayList<MarketCandle> flat(int count) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) bars.add(candle(i, 100, 1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static MarketCandle candle(int i, long price, long volume) {
        var p = BigDecimal.valueOf(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                volume, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = signal();
        var ctx = context(bars, 21);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-011",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("104"),new BigDecimal("100.36"),new BigDecimal("111.28"));
    }
}
