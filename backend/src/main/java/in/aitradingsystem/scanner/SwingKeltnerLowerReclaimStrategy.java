package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Daily Keltner-channel lower-band reclaim (catalog STR-041 "Keltner Mean Reversion", proposed spec).
 *
 * <p>Keltner: middle = EMA(20), lower = EMA(20) - 2 x ATR(10). Long research candidate when the previous
 * close was below its lower band and the latest close is back above the latest lower band and above the
 * previous close. Stop: lowest low of the last 5 sessions. Target: the middle band when it lies above the
 * close, otherwise 2R.
 */
@Component
public final class SwingKeltnerLowerReclaimStrategy implements ScannerStrategy {
    public static final String NAME = "SWING_KELTNER_LOWER_RECLAIM_V1";
    private static final int EMA_PERIOD = 20;
    private static final int ATR_PERIOD = 10;
    private static final double MULTIPLIER = 2.0;
    private static final int STOP_LOOKBACK = 5;
    private static final BigDecimal RISK_REWARD = new BigDecimal("2");

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return 40; }

    @Override
    public StrategyDescriptor descriptor() {
        return SwingSupport.dailyDescriptor(NAME, "1", "Keltner(20,2) Lower-Band Reclaim (Swing)", minimumCandles());
    }

    @Override
    public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (SwingSupport.notDaily(context)) return Optional.empty();
        List<MarketCandle> bars = context.candles();
        if (bars.size() < minimumCandles()) return Optional.empty();
        int last = bars.size() - 1;
        double ema = SwingIndicators.ema(bars, last, EMA_PERIOD);
        double lowerNow = ema - MULTIPLIER * SwingIndicators.atr(bars, last, ATR_PERIOD);
        double emaPrev = SwingIndicators.ema(bars, last - 1, EMA_PERIOD);
        double lowerPrev = emaPrev - MULTIPLIER * SwingIndicators.atr(bars, last - 1, ATR_PERIOD);

        MarketCandle latest = bars.get(last);
        double closeNow = latest.close().doubleValue();
        double closePrev = bars.get(last - 1).close().doubleValue();
        if (!(closePrev < lowerPrev && closeNow > lowerNow && closeNow > closePrev)) return Optional.empty();

        BigDecimal close = latest.close();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - (STOP_LOOKBACK - 1), last + 1);
        BigDecimal middle = BigDecimal.valueOf(ema);
        BigDecimal target = middle.compareTo(close) > 0
                ? middle : SwingSupport.rewardTarget(close, stop, RISK_REWARD);
        double score = 0.58 + Math.min(0.25, (closeNow - lowerNow) / Math.max(closeNow, 1.0));
        return SwingSupport.longCandidate(context, NAME, score, close, stop, target, latest.candleTime(),
                List.of("CLOSE_RECLAIMED_KELTNER_LOWER", "CLOSE_ABOVE_PRIOR_CLOSE"));
    }
}
