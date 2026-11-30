package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily EMA(20)/EMA(50) golden cross (catalog STR-002 "EMA Cross", proposed spec).
 *
 * <p>Long research candidate when EMA(20) crosses above EMA(50) on the latest completed bar (previously at
 * or below). Stop: lowest low of the last 10 sessions; target 2R.
 */
@Component
public final class SwingEmaCrossStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_EMA_CROSS_V1";
    private static final int FAST = 20;
    private static final int SLOW = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return SLOW + 10; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "EMA(20)/EMA(50) Golden Cross (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double fastNow = SwingIndicators.ema(bars, last, FAST);
        double slowNow = SwingIndicators.ema(bars, last, SLOW);
        double fastPrev = SwingIndicators.ema(bars, last - 1, FAST);
        double slowPrev = SwingIndicators.ema(bars, last - 1, SLOW);
        if (!(fastPrev <= slowPrev && fastNow > slowNow)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.60, close, stop, target, latest.candleTime(),
                List.of("EMA20_CROSS_ABOVE_EMA50"));
    }
}
