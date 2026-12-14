package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayRsiMomentumResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayRsiMomentumResearchStrategy strategy = new IntradayRsiMomentumResearchStrategy();

    @Test void freshRsiCrossProducesDeterministicCandidate() {
        var bars = signal(102);
        var ctx = context(bars, 30);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(102).compareTo(candidate.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(99).compareTo(candidate.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(108).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_RSI14_CROSS_ABOVE_50",
                "RSI14_AT_MOST_70", "CLOSE_ABOVE_20_BAR_SMA", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void overboughtJumpIsRejectedDespiteFreshCross() {
        var bars = signal(130);
        assertTrue(SwingIndicators.rsi(bars, 28, 14) <= 50);
        assertTrue(SwingIndicators.rsi(bars, 29, 14) > 70);
        assertTrue(strategy.evaluate(context(bars, 30)).isEmpty());
    }

    @Test void bearishMoveAndFlatHistoryAbstain() {
        assertTrue(strategy.evaluate(context(signal(98), 30)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(30), 30)).isEmpty());
    }

    @Test void insufficientHistoryAbstains() {
        var bars = signal(102);
        bars.removeLast();
        assertTrue(strategy.evaluate(context(bars, 29)).isEmpty());
    }

    @Test void sustainedMomentumDoesNotRepeatSignal() {
        var bars = signal(102);
        bars.add(candle(30, 103, 1000));
        assertTrue(strategy.evaluate(context(bars, 31)).isEmpty());
    }

    @Test void staleAndIncompleteLatestBarAbstain() {
        var bars = signal(102);
        assertTrue(strategy.evaluate(context(bars, 31)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(30 * 300L - 1), bars)).isEmpty());
    }

    @Test void missingAndDuplicateBarsAbstain() {
        var missing = signal(102);
        missing.add(candle(30, 103, 1000));
        missing.remove(5);
        assertTrue(strategy.evaluate(context(missing, 31)).isEmpty());
        var duplicate = signal(102);
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 30)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars = signal(102);
        var at = OPEN.plusSeconds(30 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void previousSessionDoesNotChangeRsiSeed() {
        var bars = signal(102);
        var expected = strategy.evaluate(context(bars, 30)).orElseThrow();
        var first = bars.getFirst();
        var earlier = OPEN.minusSeconds(86400);
        bars.addFirst(new MarketCandle(100L, first.instrumentId(), first.exchange(), first.tradingSymbol(),
                first.symbolToken(), first.catalogueVersion(), first.interval(), earlier,
                BigDecimal.valueOf(200), BigDecimal.valueOf(201), BigDecimal.valueOf(199),
                BigDecimal.valueOf(200), 1000, "TEST_FIXTURE", earlier.plusSeconds(300)));
        assertEquals(expected, strategy.evaluate(context(bars, 30)).orElseThrow());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = signal(102);
        bars.set(0, candle(0, 100, 0));
        assertTrue(strategy.evaluate(context(bars, 30)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(75), 75)).isEmpty());
    }

    private static ArrayList<MarketCandle> signal(long latest) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 29; i++) bars.add(candle(i, 100 + i % 2, 1000));
        bars.add(candle(29, latest, 1000));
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
        var bars = signal(102);
        var ctx = context(bars, 30);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-013",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(102),BigDecimal.valueOf(99),BigDecimal.valueOf(108));
    }
}
