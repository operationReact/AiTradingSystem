package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Supertrend(10, 3) bullish flip (catalog STR-003 "Supertrend", proposed spec).
 *
 * <p>Long research candidate when the Supertrend turns from downtrend on the previous completed bar
 * to uptrend on the latest completed bar. Stop is the Supertrend line itself (lower band) at the latest
 * bar; target is 2R. Candidates whose stop is not below the close fail closed.
 */
@Component
public final class SwingSupertrendFlipStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_SUPERTREND_FLIP_V1";
    private static final int ATR_PERIOD = 10;
    private static final double MULTIPLIER = 3.0;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return 40; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Supertrend(10,3) Bullish Flip (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double[] now = SwingRuleIndicators.superTrend(bars, last, ATR_PERIOD, MULTIPLIER);
        double[] prev = SwingRuleIndicators.superTrend(bars, last - 1, ATR_PERIOD, MULTIPLIER);
        if (!(prev[1] < 0 && now[1] > 0)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        BigDecimal stop = BigDecimal.valueOf(now[0]);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.60, close, stop, target, latest.candleTime(),
                List.of("SUPERTREND_FLIP_TO_UPTREND"));
    }
}
