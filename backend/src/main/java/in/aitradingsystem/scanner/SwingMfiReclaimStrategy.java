package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Money Flow Index(14) reclaim of 20 (catalog STR-067 "Money Flow Index", proposed spec).
 *
 * <p>Long research candidate when MFI(14) crosses above 20 on the latest completed bar (previously at or
 * below) and the close sits above its 50-day SMA. Stop: lowest low of the last 10 sessions; 2R target.
 */
@Component
public final class SwingMfiReclaimStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_MFI_RECLAIM_V1";
    private static final int MFI_PERIOD = 14;
    private static final double OVERSOLD = 20.0;
    private static final int TREND_SMA = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return TREND_SMA + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Money Flow Index(14) Reclaim of 20 (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double now = SwingRuleIndicators.mfi(bars, last, MFI_PERIOD);
        double prev = SwingRuleIndicators.mfi(bars, last - 1, MFI_PERIOD);
        if (!(prev <= OVERSOLD && now > OVERSOLD)) return Optional.empty();

        MarketCandle latest = bars.get(last);
        BigDecimal close = latest.close();
        if (close.doubleValue() <= SwingIndicators.sma(bars, last, TREND_SMA)) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.58 + Math.min(0.30, (now - OVERSOLD) / 100.0), close,
                stop, target, latest.candleTime(), List.of("MFI14_RECLAIM_ABOVE_20", "CLOSE_ABOVE_50_DAY_SMA"));
    }
}
