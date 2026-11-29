package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Chaikin Money Flow(20) zero-line cross (catalog STR-066 "Chaikin Money Flow", proposed spec).
 *
 * <p>Long research candidate when CMF(20) crosses above zero on the latest completed bar (previously
 * at or below) and the close sits above its 50-day SMA. Stop: lowest low of the last 10 sessions; 2R target.
 */
@Component
public final class SwingCmfZeroCrossStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_CMF_ZERO_CROSS_V1";
    private static final int CMF_PERIOD = 20;
    private static final int TREND_SMA = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return TREND_SMA + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Chaikin Money Flow(20) Zero Cross (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double now = SwingRuleIndicators.cmf(bars, last, CMF_PERIOD);
        double prev = SwingRuleIndicators.cmf(bars, last - 1, CMF_PERIOD);
        if (!(prev <= 0.0 && now > 0.0)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        if (close.doubleValue() <= SwingIndicators.sma(bars, last, TREND_SMA)) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.58 + Math.min(0.30, now * 0.3), close, stop, target,
                latest.candleTime(), List.of("CMF20_CROSS_ABOVE_ZERO", "CLOSE_ABOVE_50_DAY_SMA"));
    }
}
