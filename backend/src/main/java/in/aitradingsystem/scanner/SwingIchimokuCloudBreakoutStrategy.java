package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Ichimoku (9, 26, 52) cloud breakout (catalog STR-006 "Ichimoku Cloud", proposed spec).
 *
 * <p>Cloud at bar t is the top of spans computed 26 bars earlier: top(t) = max(SpanA, SpanB) at t-26, where
 * SpanA = (Tenkan(9) + Kijun(26)) / 2 and SpanB = 52-bar midpoint, each midpoint = (highest high + lowest
 * low) / 2. Long research candidate when the close crosses above the cloud top on the latest bar (previously
 * at or below). Stop: Kijun(26) at the latest bar; target 2R.
 */
@Component
public final class SwingIchimokuCloudBreakoutStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_ICHIMOKU_CLOUD_BREAKOUT_V1";
    private static final int TENKAN = 9;
    private static final int KIJUN = 26;
    private static final int SENKOU_B = 52;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return SENKOU_B + KIJUN + 2; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Ichimoku Cloud Breakout (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double topNow = cloudTop(bars, last);
        double topPrev = cloudTop(bars, last - 1);
        MarketCandle latest = bars.get(last);
        double closeNow = latest.close().doubleValue();
        double closePrev = bars.get(last - 1).close().doubleValue();
        if (!(closePrev <= topPrev && closeNow > topNow)) return Optional.empty();

        BigDecimal close = latest.close();
        BigDecimal stop = BigDecimal.valueOf(SwingRuleIndicators.midpoint(bars, last, KIJUN));
        BigDecimal target = SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        return SwingSupport.longCandidate(context, NAME, 0.60, close, stop, target, latest.candleTime(),
                List.of("CLOSE_CROSSED_ABOVE_ICHIMOKU_CLOUD"));
    }

    /** Cloud top visible at bar {@code t}: the larger of the two spans computed {@link #KIJUN} bars earlier. */
    private static double cloudTop(List<MarketCandle> bars, int t) {
        int e = t - KIJUN;
        double spanA = (SwingRuleIndicators.midpoint(bars, e, TENKAN) + SwingRuleIndicators.midpoint(bars, e, KIJUN)) / 2.0;
        double spanB = SwingRuleIndicators.midpoint(bars, e, SENKOU_B);
        return Math.max(spanA, spanB);
    }
}
