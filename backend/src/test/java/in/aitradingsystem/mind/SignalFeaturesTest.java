package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SignalFeaturesTest {
    private static MarketCandle c(int i, double close, long volume) {
        var t = Instant.parse("2026-12-21T03:45:00Z").plusSeconds(300L * i);
        var p = BigDecimal.valueOf(close);
        return new MarketCandle(i, 1, "NSE", "X-EQ", "1", null, "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE),
            p.subtract(BigDecimal.ONE), p, volume, "TEST", t);
    }

    @Test void recordsVolumeRatioRsiAndVwapFromTheSameCandles() {
        var candles = new ArrayList<MarketCandle>();
        for (int i = 0; i < 25; i++) candles.add(c(i, 100 + i, 1000));
        candles.add(c(25, 130, 3000));
        var f = SignalFeatures.of(candles);
        assertEquals(3.0, f.get("volumeRatio20"));
        assertEquals(100.0, f.get("rsi14")); // only rising closes
        assertEquals(Boolean.TRUE, f.get("aboveEma20"));
        assertNotNull(f.get("vwapDistancePercent"));
        assertEquals(130.0, f.get("close"));
    }

    @Test void shortHistoryLeavesIndicatorsOutRatherThanGuessing() {
        var f = SignalFeatures.of(List.of(c(0, 100, 10), c(1, 101, 10)));
        assertFalse(f.containsKey("rsi14"));
        assertFalse(f.containsKey("volumeRatio20"));
        assertTrue(SignalFeatures.of(List.of()).isEmpty());
    }

    @Test void dailyBarsGiveDayChangeWithoutIntradayVwap() {
        var candles = new ArrayList<MarketCandle>();
        for (int i = 0; i < 25; i++) candles.add(c(i, 100 + i, 1000));
        var f = SignalFeatures.daily(candles);
        assertFalse(f.containsKey("vwap"));
        assertFalse(f.containsKey("vwapDistancePercent"));
        assertEquals(0.81, f.get("dayChangePercent")); // 123 -> 124
        assertNotNull(f.get("rsi14"));
        assertEquals(Boolean.TRUE, f.get("aboveEma20"));
    }
}
