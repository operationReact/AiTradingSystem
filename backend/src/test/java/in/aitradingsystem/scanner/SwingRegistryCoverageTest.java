package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Every swing evaluator on dev must register in the production StrategyRegistry with a unique code and a
 * SWING descriptor, and must evaluate a completed-bar daily series without throwing.
 */
class SwingRegistryCoverageTest {
    private static final Set<String> EXPECTED_SWING_CODES = Set.of(
            "SWING_DONCHIAN_BREAKOUT_V1", "SWING_EMA_PULLBACK_V1", "SWING_RSI2_MEANREV_V1", "SWING_MACD_CROSS_V1",
            "SWING_BOLLINGER_REVERSION_V1", "SWING_NEW_HIGH_VOLUME_V1", "SWING_GOLDEN_REGIME_PULLBACK_V1",
            "SWING_ATR_TREND_V1", "SWING_RSI_MOMENTUM_V1", "SWING_SUPERTREND_FLIP_V1", "SWING_ADX_DI_CROSS_V1",
            "SWING_STOCHASTIC_MOMENTUM_V1", "SWING_CMF_ZERO_CROSS_V1", "SWING_MFI_RECLAIM_V1",
            "SWING_KELTNER_LOWER_RECLAIM_V1", "SWING_EMA_CROSS_V1", "SWING_52W_HIGH_BREAKOUT_V1",
            "SWING_ICHIMOKU_CLOUD_BREAKOUT_V1", "SWING_PSAR_FLIP_V1");

    private static List<ScannerStrategy> allSwing() {
        return List.of(new SwingDonchianBreakoutStrategy(), new SwingEmaPullbackStrategy(),
                new SwingRsi2MeanReversionStrategy(), new SwingMacdCrossStrategy(),
                new SwingBollingerReversionStrategy(), new SwingNewHighVolumeStrategy(),
                new SwingGoldenRegimePullbackStrategy(), new SwingAtrTrendStrategy(),
                new SwingRsiMomentumStrategy(), new SwingSupertrendFlipStrategy(), new SwingAdxDiCrossStrategy(),
                new SwingStochasticMomentumStrategy(), new SwingCmfZeroCrossStrategy(), new SwingMfiReclaimStrategy(),
                new SwingKeltnerLowerReclaimStrategy(), new SwingEmaCrossStrategy(),
                new SwingWeekHigh52BreakoutStrategy(), new SwingIchimokuCloudBreakoutStrategy(),
                new SwingParabolicSarFlipStrategy());
    }

    @Test
    void allNineteenSwingEvaluatorsRegisterWithUniqueDailySwingDescriptors() {
        StrategyRegistry registry = new StrategyRegistry(allSwing());
        List<StrategyDescriptor> swing = registry.descriptors().stream()
                .filter(d -> d.tradingStyle() == TradingStyle.SWING).toList();
        assertEquals(19, swing.size());
        assertEquals(EXPECTED_SWING_CODES, swing.stream().map(StrategyDescriptor::code).collect(Collectors.toSet()));
        for (StrategyDescriptor d : swing) {
            assertEquals(Set.of(HistoricalCandleInterval.ONE_DAY), d.supportedIntervals(), d.code());
        }
    }

    @Test
    void allNineteenEvaluateCompletedDailyBarsWithoutThrowing() {
        List<MarketCandle> bars = new ArrayList<>();
        Instant t0 = Instant.parse("2025-01-01T10:00:00Z");
        double close = 100.0;
        for (int i = 0; i < 260; i++) {
            double step = (i / 20) % 2 == 0 ? 0.6 : -0.4;
            double open = close;
            close += step;
            Instant t = t0.plus(Duration.ofDays(i));
            bars.add(new MarketCandle(i + 1, 1L, "NSE", "RELIANCE-EQ", "2885",
                    UUID.fromString("00000000-0000-0000-0000-000000000001"), HistoricalCandleInterval.ONE_DAY.name(), t,
                    bd(open), bd(Math.max(open, close) + 0.5), bd(Math.min(open, close) - 0.5), bd(close),
                    1000L, "TEST_FIXTURE", t));
        }
        ScanContext ctx = new ScanContext(1L, "RELIANCE-EQ", "NSE", HistoricalCandleInterval.ONE_DAY.name(),
                bars.get(bars.size() - 1).candleTime().plus(Duration.ofHours(6)), bars);
        int evaluated = 0;
        for (ScannerStrategy s : allSwing()) {
            var candidate = s.evaluate(ctx);
            evaluated++;
            candidate.ifPresent(c -> {
                assertTrue(c.suggestedStop().compareTo(c.referencePrice()) < 0, c.strategy());
                assertTrue(c.suggestedTarget().compareTo(c.referencePrice()) > 0, c.strategy());
            });
        }
        assertEquals(19, evaluated);
    }

    private static BigDecimal bd(double v) {
        return new BigDecimal(Double.toString(v));
    }
}
