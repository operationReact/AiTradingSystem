package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily 52-week (252-session) high breakout (catalog STR-026 "52-Week High Breakout", proposed spec).
 *
 * <p>Long research candidate when the latest close exceeds the highest high of the prior 252 sessions
 * (the latest bar excluded). Stop: lowest low of the last 10 sessions; target 2R.
 */
@Component
public final class SwingWeekHigh52BreakoutStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_52W_HIGH_BREAKOUT_V1";
    private static final int LOOKBACK = 252;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return LOOKBACK + 1; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "52-Week High Breakout (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        BigDecimal priorHigh = IndicatorMath.highestHigh(bars, last - LOOKBACK, last);
        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        if (close.compareTo(priorHigh) <= 0) return Optional.empty();

        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.62, close, stop, target, latest.candleTime(),
                List.of("CLOSE_ABOVE_PRIOR_252_SESSION_HIGH"));
    }
}
