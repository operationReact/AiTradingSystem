package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily ADX(14) directional cross (catalog STR-004 "ADX Trend Strength", proposed spec).
 *
 * <p>Long research candidate when +DI crosses above -DI on the latest completed bar (previously at or
 * below) and ADX(14) is at least 25, i.e. the cross occurs in a trending regime. Stop is the lowest low of
 * the last 10 sessions; target 2R.
 */
@Component
public final class SwingAdxDiCrossStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_ADX_DI_CROSS_V1";
    private static final int PERIOD = 14;
    private static final double ADX_THRESHOLD = 25.0;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return 2 * PERIOD + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "ADX(14) +DI/-DI Cross (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double[] now = SwingRuleIndicators.adxDi(bars, last, PERIOD);
        double[] prev = SwingRuleIndicators.adxDi(bars, last - 1, PERIOD);
        if (!(prev[0] <= prev[1] && now[0] > now[1] && now[2] >= ADX_THRESHOLD)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        double score = 0.55 + Math.min(0.30, Math.max(0.0, (now[2] - ADX_THRESHOLD) / 50.0));
        return SwingSupport.longCandidate(context, NAME, score, close, stop, target, latest.candleTime(),
                List.of("PLUS_DI_CROSS_ABOVE_MINUS_DI", "ADX14_AT_LEAST_25"));
    }
}
