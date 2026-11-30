package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Parabolic SAR bullish flip (catalog STR-007 "Parabolic SAR", proposed spec, Wilder step 0.02 / max 0.20).
 *
 * <p>Long research candidate when the SAR flips from downtrend on the previous completed bar to uptrend on the
 * latest. Stop: the SAR value at the latest bar (must sit below the close, else fail closed); target 2R.
 */
@Component
public final class SwingParabolicSarFlipStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_PSAR_FLIP_V1";
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return 12; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Parabolic SAR Bullish Flip (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double[] now = SwingRuleIndicators.parabolicSar(bars, last);
        double[] prev = SwingRuleIndicators.parabolicSar(bars, last - 1);
        if (!(prev[1] < 0 && now[1] > 0)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        BigDecimal stop = BigDecimal.valueOf(now[0]);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.58, close, stop, target, latest.candleTime(),
                List.of("PSAR_FLIP_TO_UPTREND"));
    }
}
