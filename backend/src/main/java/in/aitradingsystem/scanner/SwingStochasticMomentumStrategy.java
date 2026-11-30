package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Stochastic(14,3) momentum cross (catalog STR-018 "Stochastic Momentum", proposed spec).
 *
 * <p>Long research candidate when %K(14) crosses above %D(3) on the latest completed bar (previously at or
 * below), %K is at least 50 and the close sits above its 50-day SMA. Stop is the lowest low of the last 10
 * sessions; target 2R.
 */
@Component
public final class SwingStochasticMomentumStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_STOCHASTIC_MOMENTUM_V1";
    private static final int K_PERIOD = 14;
    private static final int D_SMOOTH = 3;
    private static final double K_FLOOR = 50.0;
    private static final int TREND_SMA = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return TREND_SMA + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Stochastic(14,3) Momentum Cross (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double kNow = SwingRuleIndicators.stochK(bars, last, K_PERIOD);
        double dNow = SwingRuleIndicators.stochD(bars, last, K_PERIOD, D_SMOOTH);
        double kPrev = SwingRuleIndicators.stochK(bars, last - 1, K_PERIOD);
        double dPrev = SwingRuleIndicators.stochD(bars, last - 1, K_PERIOD, D_SMOOTH);
        if (!(kPrev <= dPrev && kNow > dNow && kNow >= K_FLOOR)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        if (close.doubleValue() <= SwingIndicators.sma(bars, last, TREND_SMA)) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        double score = 0.55 + Math.min(0.30, Math.max(0.0, (kNow - K_FLOOR) / 100.0));
        return SwingSupport.longCandidate(context, NAME, score, close, stop, target, latest.candleTime(),
                List.of("STOCH_K_CROSS_ABOVE_D", "STOCH_K_AT_LEAST_50", "CLOSE_ABOVE_50_DAY_SMA"));
    }
}
