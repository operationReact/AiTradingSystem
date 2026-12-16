package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily RSI(14) momentum cross (catalog STR-013 "RSI Momentum", proposed spec).
 *
 * <p>Long research candidate on the latest completed daily bar when RSI(14) crosses above 50
 * (previous bar at or below 50, latest above 50) and the close sits above its 50-day SMA. Stop is the
 * lowest low of the last 10 sessions; target 2R. No lookahead: only bars up to the latest are read.
 */
@Component
public final class SwingRsiMomentumStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_RSI_MOMENTUM_V1";
    private static final int RSI_PERIOD = 14;
    private static final double MIDLINE = 50.0;
    private static final int TREND_SMA = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return TREND_SMA + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "RSI(14) Momentum Cross (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        MarketCandle latest = bars.get(last);
        var pair = SwingIndicators.rsiPair(bars, last, RSI_PERIOD);
        double rsiNow = pair.current();
        double rsiPrev = pair.previous();
        if (!(rsiPrev <= MIDLINE && rsiNow > MIDLINE)) return Optional.empty();
        double sma = SwingIndicators.sma(bars, last, TREND_SMA);
        if (latest.close().doubleValue() <= sma) return Optional.empty();

        BigDecimal close = latest.close();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        double score = 0.55 + Math.min(0.30, Math.max(0.0, (rsiNow - MIDLINE) / 50.0));
        return SwingSupport.longCandidate(context, NAME, score, close, stop, target, latest.candleTime(),
                List.of("RSI14_CROSS_ABOVE_50", "CLOSE_ABOVE_50_DAY_SMA"));
    }
}
