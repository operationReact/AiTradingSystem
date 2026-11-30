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

/**
 * Batch-2 daily swing rules (STR-066, STR-067, STR-041). Positive fixtures are built so the latest
 * completed bar satisfies exactly the stated rule; the rest fail closed.
 */
class SwingRuleBatch2StrategiesTest {
    private static final Instant DAY0 = Instant.parse("2025-01-01T10:00:00Z");
    private static final String DAILY = HistoricalCandleInterval.ONE_DAY.name();

    @Test
    void cmfCrossesAboveZeroWithCloseAboveSma() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 31; i++) closes.add(80.0 + i);                  // rising prefix to 110
        for (int k = 0; k < 20; k++) closes.add(k % 2 == 0 ? 111.0 : 110.0); // balanced block: CMF(20) = 0
        closes.add(112.0);                                                   // up close near high: CMF > 0
        assertCandidate(new SwingCmfZeroCrossStrategy(), series(closes), SwingCmfZeroCrossStrategy.NAME);
    }

    @Test
    void mfiReclaimsTwentyFromOversoldOnLatestBar() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 60; i++) closes.add(100.0 + i);
        // 14-bar window ending the bar before the trigger: 2 up-bars, 12 down-bars -> MFI ~14 (<=20)
        double[] diffs = {-1, 1, -1, -1, -1, -1, -1, 1, -1, -1, -1, -1, -1, -1, 1}; // last diff is the trigger bar
        double c = closes.get(closes.size() - 1);
        for (double d : diffs) {
            c += d;
            closes.add(c);
        }
        assertCandidate(new SwingMfiReclaimStrategy(), series(closes), SwingMfiReclaimStrategy.NAME);
    }

    @Test
    void keltnerLowerBandReclaimAfterDipBelowBand() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 60; i++) closes.add(100.0 + i);                 // trend: EMA lags well below close
        closes.add(140.0);                                                   // dip closes below lower band
        closes.add(149.0);                                                   // reclaim above lower band
        assertCandidate(new SwingKeltnerLowerReclaimStrategy(), series(closes), SwingKeltnerLowerReclaimStrategy.NAME);
    }

    @Test
    void noCrossWithoutFreshTransitionOnLatestBar() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 80; i++) closes.add(100.0 + i);                 // persistently strong, no fresh cross
        List<MarketCandle> bars = series(closes);
        assertFalse(new SwingCmfZeroCrossStrategy().evaluate(ctx(bars)).isPresent());
        assertFalse(new SwingMfiReclaimStrategy().evaluate(ctx(bars)).isPresent());
        assertFalse(new SwingKeltnerLowerReclaimStrategy().evaluate(ctx(bars)).isPresent());
    }

    @Test
    void failsClosedOnWarmupAndFlatHistory() {
        List<MarketCandle> short12 = series(Collections.nCopies(12, 100.0));
        assertFalse(new SwingCmfZeroCrossStrategy().evaluate(ctx(short12)).isPresent());
        assertFalse(new SwingMfiReclaimStrategy().evaluate(ctx(short12)).isPresent());
        assertFalse(new SwingKeltnerLowerReclaimStrategy().evaluate(ctx(short12)).isPresent());
        List<MarketCandle> flat = series(Collections.nCopies(90, 100.0));
        assertFalse(new SwingCmfZeroCrossStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingMfiReclaimStrategy().evaluate(ctx(flat)).isPresent());
        assertFalse(new SwingKeltnerLowerReclaimStrategy().evaluate(ctx(flat)).isPresent());
    }

    @Test
    void intradayIntervalIsInert() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 60; i++) closes.add(100.0 + i);
        closes.add(140.0);
        closes.add(149.0);
        List<MarketCandle> bars = series(closes);
        ScanContext intraday = new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", lastPlus(bars), bars);
        assertFalse(new SwingKeltnerLowerReclaimStrategy().evaluate(intraday).isPresent());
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

    /** Daily bars from closes: open = previous close, high/low = max/min(open,close) +/- 0.5, volume 1000. */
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
