package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMacdSignalResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMacdSignalResearchStrategy strategy = new IntradayMacdSignalResearchStrategy();

    @Test void belowZeroCrossProducesDeterministicCandidate() {
        var bars = recovery(68);
        var ctx = context(bars, 60);
        var result = strategy.evaluate(ctx).orElseThrow();
        assertEquals(result, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), result.strategy());
        assertEquals(0, BigDecimal.valueOf(68).compareTo(result.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(59).compareTo(result.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(86).compareTo(result.suggestedTarget()));
        assertTrue(result.reasons().containsAll(List.of("MACD_CROSSED_ABOVE_SIGNAL_BELOW_ZERO",
                "RISING_MACD_AND_CLOSE", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
        assertTrue(SwingIndicators.macdLine(bars, 59, 12, 26) < 0.0);
    }

    @Test void positiveMacdCrossoverBelongsToDifferentRegime() {
        var bars = recovery(200);
        assertTrue(SwingIndicators.macdLine(bars, 59, 12, 26) > 0.0);
        assertTrue(SwingIndicators.macdLine(bars, 59, 12, 26) > SwingIndicators.macdSignal(bars, 59, 12, 26, 9));
        assertTrue(strategy.evaluate(context(bars, 60)).isEmpty());
    }

    @Test void failedRecoveryAndInsufficientHistoryAbstain() {
        assertTrue(strategy.evaluate(context(recovery(61), 60)).isEmpty());
        var bars = recovery(68);
        bars.removeLast();
        assertTrue(strategy.evaluate(context(bars, 59)).isEmpty());
    }

    @Test void sustainedMomentumDoesNotRepeatSignal() {
        var bars = recovery(68);
        bars.add(candle(60, 69, 1000));
        assertTrue(strategy.evaluate(context(bars, 61)).isEmpty());
    }

    @Test void incompleteAndStaleLatestBarAbstain() {
        var bars = recovery(68);
        assertTrue(strategy.evaluate(context(bars, 61)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(60 * 300L - 1), bars)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = recovery(68);
        bars.add(candle(60, 69, 1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 61)).isEmpty());
        var duplicate = recovery(68);
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 60)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = recovery(68);
        var at = OPEN.plusSeconds(60 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = recovery(68);
        bars.set(0, candle(0, 120, 0));
        assertTrue(strategy.evaluate(context(bars, 60)).isEmpty());
        var close = new ArrayList<MarketCandle>();
        for (int i = 0; i < 73; i++) close.add(candle(i, 135-i, 1000));
        close.add(candle(73, 60, 1000));
        close.add(candle(74, 68, 1000));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
    }

    @Test void flatHistoryAbstains() {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 60; i++) bars.add(candle(i, 100, 1000));
        assertTrue(strategy.evaluate(context(bars, 60)).isEmpty());
    }

    private static ArrayList<MarketCandle> recovery(long latest) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 58; i++) bars.add(candle(i, 120-i, 1000));
        bars.add(candle(58, 60, 1000));
        bars.add(candle(59, latest, 1000));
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
        var bars = recovery(68);
        var ctx = context(bars, 60);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-016",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(68),BigDecimal.valueOf(59),BigDecimal.valueOf(86));
    }
}
