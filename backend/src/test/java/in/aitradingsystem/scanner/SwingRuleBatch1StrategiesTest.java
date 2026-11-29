package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Batch-1 daily swing rules (STR-003, STR-004, STR-013, STR-018). Each positive fixture is built so the
 * latest completed bar satisfies exactly one rule; negative, warm-up, flat and intraday cases fail closed.
 */
class SwingRuleBatch1StrategiesTest {
    private static final Instant DAY0 = Instant.parse("2025-01-01T10:00:00Z");
    private static final String DAILY = HistoricalCandleInterval.ONE_DAY.name();

    // ---- positive: exactly one trigger on the latest completed bar ----

    @Test
    void rsiMomentumCrossesAbove50WithCloseAboveSma() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 50; i++) closes.add(100.0 + 0.5 * i);          // rising to 124.5
        for (int i = 1; i <= 14; i++) closes.add(124.5 - 1.0 * i);         // 14 losses down to 110.5
        closes.add(125.5);                                                  // single rebound bar
        assertCandidate(new SwingRsiMomentumStrategy(), series(closes), SwingRsiMomentumStrategy.NAME);
    }

    @Test
    void supertrendFlipsToUptrendOnLatestBar() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 40; i++) closes.add(200.0 - 2.5 * i);          // steady downtrend to 102.5
        closes.add(132.5);                                                  // jump through the upper band
        assertCandidate(new SwingSupertrendFlipStrategy(), series(closes), SwingSupertrendFlipStrategy.NAME);
    }

    @Test
    void adxDiPlusCrossesAboveMinusInTrendingRegime() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 40; i++) closes.add(200.0 - 2.5 * i);          // sustained downtrend (-DI dominant)
        closes.add(160.0);                                                  // strong up-jump: +DI crosses above -DI
        assertCandidate(new SwingAdxDiCrossStrategy(), series(closes), SwingAdxDiCrossStrategy.NAME);
    }

    @Test
    void stochasticKCrossesAboveDWhileInUptrend() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 60; i++) closes.add(100.0 + i);                 // rising to 159
        closes.add(155.0);
        closes.add(151.0);
        closes.add(147.0);                                                  // pullback
        closes.add(157.0);                                                  // K crosses above D
        assertCandidate(new SwingStochasticMomentumStrategy(), series(closes), SwingStochasticMomentumStrategy.NAME);
    }

    // ---- negative, warm-up, flat, intraday-inert ----

    @Test
    void noSignalWhenNoCrossHappensOnLatestBar() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 60; i++) closes.add(100.0 + i);                 // steady uptrend, no fresh cross
        List<MarketCandle> bars = series(closes);
        assertFalse(new SwingRsiMomentumStrategy().evaluate(ctx(bars)).isPresent());
        assertFalse(new SwingStochasticMomentumStrategy().evaluate(ctx(bars)).isPresent());
        assertFalse(new SwingAdxDiCrossStrategy().evaluate(ctx(bars)).isPresent());
        assertFalse(new SwingSupertrendFlipStrategy().evaluate(ctx(bars)).isPresent());
    }

    @Test
    void failsClosedWithInsufficientWarmup() {
        List<MarketCandle> short10 = series(List.of(100.0, 101.0, 102.0, 103.0, 104.0, 105.0, 106.0, 107.0, 108.0, 109.0));
        assertFalse(new SwingRsiMomentumStrategy().evaluate(ctx(short10)).isPresent());
        assertFalse(new SwingSupertrendFlipStrategy().evaluate(ctx(short10)).isPresent());
        assertFalse(new SwingAdxDiCrossStrategy().evaluate(ctx(short10)).isPresent());
        assertFalse(new SwingStochasticMomentumStrategy().evaluate(ctx(short10)).isPresent());
    }

    @Test
    void flatSeriesProducesNoCandidate() {
        List<MarketCandle> flat = series(java.util.Collections.nCopies(90, 100.0));
        assertFalse(new SwingRsiMomentumStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingStochasticMomentumStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingAdxDiCrossStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingSupertrendFlipStrategy().evaluate(ctx(flat)).isPresent());
    }

    @Test
    void intradayIntervalIsInert() {
        List<MarketCandle> bars = series(positiveRsiCloses());
        ScanContext intraday = new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", lastPlus(bars), bars);
        assertFalse(new SwingRsiMomentumStrategy().evaluate(intraday).isPresent());
    }

    @Test
    void descriptorsAreDailySwingAndDistinct() {
        List<ScannerStrategy> strategies = List.of(new SwingRsiMomentumStrategy(), new SwingSupertrendFlipStrategy(),
                new SwingAdxDiCrossStrategy(), new SwingStochasticMomentumStrategy());
        assertEquals(4, strategies.stream().map(s -> s.descriptor().code()).distinct().count());
        for (ScannerStrategy s : strategies) {
            assertEquals(TradingStyle.SWING, s.descriptor().tradingStyle(), s.name());
            assertEquals(s.minimumCandles(), s.descriptor().minimumCandles(), s.name());
        }
    }

    // ---- helpers ----

    private static List<Double> positiveRsiCloses() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 50; i++) closes.add(100.0 + 0.5 * i);
        for (int i = 1; i <= 14; i++) closes.add(124.5 - 1.0 * i);
        closes.add(125.5);
        return closes;
    }

    private static void assertCandidate(ScannerStrategy strategy, List<MarketCandle> bars, String code) {
        ScanContext ctx = ctx(bars);
        Optional<ScanCandidate> first = strategy.evaluate(ctx);
        assertTrue(first.isPresent(), "expected candidate for " + code);
        ScanCandidate c = first.get();
        assertEquals(c, strategy.evaluate(ctx).orElseThrow(), "determinism/" + code);
        assertEquals(code, c.strategy());
        assertTrue(c.reasons().contains(SwingSupport.RESEARCH_ONLY), "research-only/" + code);
        assertTrue(c.suggestedStop().signum() > 0, "stop>0/" + code);
        assertTrue(c.suggestedStop().compareTo(c.referencePrice()) < 0, "stop<ref/" + code);
        assertTrue(c.suggestedTarget().compareTo(c.referencePrice()) > 0, "target>ref/" + code);
        assertTrue(c.score() >= 0.0 && c.score() <= 1.0, "score/" + code);
    }

    private static ScanContext ctx(List<MarketCandle> bars) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", DAILY, lastPlus(bars), bars);
    }

    private static Instant lastPlus(List<MarketCandle> bars) {
        return bars.get(bars.size() - 1).candleTime().plus(Duration.ofHours(6));
    }

    /** Daily bars from closes: open = previous close, high/low = close +/- 0.5 (deterministic, no gaps). */
    private static List<MarketCandle> series(List<Double> closes) {
        List<MarketCandle> bars = new ArrayList<>();
        double prev = closes.get(0);
        for (int i = 0; i < closes.size(); i++) {
            double close = closes.get(i);
            double open = i == 0 ? close : prev;
            Instant t = DAY0.plus(Duration.ofDays(i));
            bars.add(new MarketCandle(i + 1, 1L, "NSE", "RELIANCE-EQ", "2885",
                    UUID.fromString("00000000-0000-0000-0000-000000000001"), DAILY, t,
                    bd(open), bd(Math.max(open, close) + 0.5), bd(Math.min(open, close) - 0.5), bd(close),
                    1000L, "TEST_FIXTURE", t));
            prev = close;
        }
        return bars;
    }

    private static BigDecimal bd(double v) {
        return new BigDecimal(Double.toString(v));
    }
}
