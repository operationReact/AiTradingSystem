package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * STR-040 intraday long-side research prototype: prior-window z-score recovery
 * from <= -2.5 to >= -1.5, with higher low and prior-window mean target. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayZScoreReversionResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_ZSCORE_REVERSION_RESEARCH_V1";
    private static final int PERIOD = 20;
    private static final int WARMUP = PERIOD + 2;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Z-Score Reversion (research)",
                Set.of(HistoricalCandleInterval.FIVE_MINUTE), WARMUP,
                TradingStyle.INTRADAY, true, "HEALTHY", true, false);
    }

    @Override public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (context == null || !"NSE".equals(context.exchange())
                || !"FIVE_MINUTE".equals(context.interval())) return Optional.empty();
        List<MarketCandle> all = context.candles();
        if (all.isEmpty()) return Optional.empty();
        MarketCandle latest = all.getLast();
        var date = latest.candleTime().atZone(INDIA).toLocalDate();
        var bars = all.stream().filter(b -> b.candleTime().atZone(INDIA).toLocalDate().equals(date)).toList();
        var open = date.atTime(LocalTime.of(9, 15)).atZone(INDIA).toInstant();
        var close = date.atTime(LocalTime.of(15, 30)).atZone(INDIA).toInstant();
        if (bars.size() < WARMUP || bars.size() > 75
                || context.evaluatedAt().isBefore(latest.candleTime().plus(BAR))
                || !context.evaluatedAt().isBefore(latest.candleTime().plus(BAR.multipliedBy(2)))
                || !context.evaluatedAt().isBefore(close)) return Optional.empty();
        for (int i = 0; i < bars.size(); i++) {
            MarketCandle b = bars.get(i);
            if (b.instrumentId() != context.instrumentId()
                    || !context.exchange().equals(b.exchange())
                    || !context.tradingSymbol().equals(b.tradingSymbol())
                    || !context.interval().equals(b.interval())
                    || !open.plus(BAR.multipliedBy(i)).equals(b.candleTime())
                    || b.volume() <= 0 || !validPrices(b)) return Optional.empty();
        }
        int last = bars.size() - 1;
        // Reference distributions exclude the observation being standardized.
        double previousMean = SwingIndicators.sma(bars, last - 2, PERIOD);
        double currentMean = SwingIndicators.sma(bars, last - 1, PERIOD);
        double previousStd = SwingIndicators.stdDev(bars, last - 2, PERIOD);
        double currentStd = SwingIndicators.stdDev(bars, last - 1, PERIOD);
        if (!Double.isFinite(previousStd) || !Double.isFinite(currentStd)
                || previousStd <= 0 || currentStd <= 0) return Optional.empty();
        double previousZ = (bars.get(last - 1).close().doubleValue() - previousMean) / previousStd;
        double currentZ = (latest.close().doubleValue() - currentMean) / currentStd;
        if (!Double.isFinite(previousZ) || !Double.isFinite(currentZ)
                || previousZ > -2.5 || currentZ < -1.5 || currentZ >= 0.0
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(bars.get(last - 1).low()) <= 0) return Optional.empty();
        BigDecimal stop = latest.low().setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = last - PERIOD; i < last; i++) sum = sum.add(bars.get(i).close());
        BigDecimal target = sum.divide(BigDecimal.valueOf(PERIOD), 2, RoundingMode.DOWN);
        if (target.subtract(latest.close()).compareTo(risk) < 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("PRIOR_WINDOW_Z_AT_MOST_MINUS_2_5", "RECOVERY_Z_AT_LEAST_MINUS_1_5_BELOW_ZERO", "BULLISH_HIGHER_LOW", "PRIOR_WINDOW_MEAN_TARGET_AT_LEAST_1R", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
