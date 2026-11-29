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
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Batch-3 daily swing rules: STR-002 EMA cross, STR-026 52-week high, STR-006 Ichimoku, STR-007 Parabolic SAR. */
class SwingRuleBatch3StrategiesTest {
    private static final Instant DAY0 = Instant.parse("2025-01-01T10:00:00Z");
    private static final String DAILY = HistoricalCandleInterval.ONE_DAY.name();

    @Test
    void emaTwentyCrossesAboveFiftyFromFlatBase() {
        List<Double> closes = new ArrayList<>(Collections.nCopies(60, 100.0));
        closes.add(101.0);                                   // EMA20 moves above EMA50 on the latest bar only
        assertCandidate(new SwingEmaCrossStrategy(), series(closes), SwingEmaCrossStrategy.NAME);
    }

    @Test
    void fiftyTwoWeekHighBreakoutOnLatestBar() {
        List<Double> closes = new ArrayList<>(Collections.nCopies(252, 100.0));
        closes.add(101.0);                                   // above the prior 252-session high (100.5)
        assertCandidate(new SwingWeekHigh52BreakoutStrategy(), series(closes), SwingWeekHigh52BreakoutStrategy.NAME);
    }

    @Test
    void ichimokuCloseCrossesAboveCloudTopOnLatestBar() {
        List<Double> closes = new ArrayList<>(Collections.nCopies(120, 100.0));
        closes.add(101.0);                                   // cloud top is 100 for both t and t-1
        assertCandidate(new SwingIchimokuCloudBreakoutStrategy(), series(closes), SwingIchimokuCloudBreakoutStrategy.NAME);
    }

    @Test
    void parabolicSarFlipsToUptrendOnLatestBar() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 11; i++) closes.add(110.0 - i);  // steady downtrend, SAR above price
        closes.add(115.0);                                   // bar high breaks above the SAR
        assertCandidate(new SwingParabolicSarFlipStrategy(), series(closes), SwingParabolicSarFlipStrategy.NAME);
    }

    @Test
    void noSignalWithoutFreshTransitionOrWithoutHistory() {
        List<MarketCandle> flat = series(new ArrayList<>(Collections.nCopies(260, 100.0)));
        assertFalse(new SwingEmaCrossStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingWeekHigh52BreakoutStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingIchimokuCloudBreakoutStrategy().evaluate(ctx(flat)).isPresent());
        List<Double> decline = new ArrayList<>();
        for (int i = 0; i < 12; i++) decline.add(110.0 - i);
        assertFalse(new SwingParabolicSarFlipStrategy().evaluate(ctx(series(decline))).isPresent());
    }

    @Test
    void failsClosedOnWarmupAndIntradayIsInert() {
        List<MarketCandle> short20 = series(new ArrayList<>(Collections.nCopies(20, 100.0)));
        assertFalse(new SwingEmaCrossStrategy().evaluate(ctx(short20)).isPresent());
        assertFalse(new SwingWeekHigh52BreakoutStrategy().evaluate(ctx(short20)).isPresent());
        assertFalse(new SwingIchimokuCloudBreakoutStrategy().evaluate(ctx(short20)).isPresent());
        List<MarketCandle> bars = series(new ArrayList<>(Collections.nCopies(60, 100.0)));
        ScanContext intraday = new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", lastPlus(bars), bars);
        assertFalse(new SwingEmaCrossStrategy().evaluate(intraday).isPresent());
        assertEquals(TradingStyle.SWING, new SwingEmaCrossStrategy().descriptor().tradingStyle());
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
    }

    private static ScanContext ctx(List<MarketCandle> bars) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", DAILY, lastPlus(bars), bars);
    }

    private static Instant lastPlus(List<MarketCandle> bars) {
        return bars.get(bars.size() - 1).candleTime().plus(Duration.ofHours(6));
    }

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
