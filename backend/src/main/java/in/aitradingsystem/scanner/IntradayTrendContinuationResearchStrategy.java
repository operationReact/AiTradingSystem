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
 * STR-021 intraday research prototype: fresh breakout from a tight five-bar consolidation
 * above a rising 20-period SMA. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayTrendContinuationResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_TREND_CONTINUATION_RESEARCH_V1";
    private static final int LOOKBACK = 5;
    private static final int TREND_PERIOD = 20;
    private static final int WARMUP = TREND_PERIOD + LOOKBACK + 1;
    private static final BigDecimal MAX_CONSOLIDATION_RANGE = new BigDecimal("0.015");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Trend Continuation (research)",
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
        int start = last - LOOKBACK;
        double earlierSma = SwingIndicators.sma(bars, start - 1, TREND_PERIOD);
        double priorSma = SwingIndicators.sma(bars, last - 1, TREND_PERIOD);
        if (!Double.isFinite(earlierSma) || !Double.isFinite(priorSma) || priorSma <= earlierSma)
            return Optional.empty();
        BigDecimal consolidationHigh = IndicatorMath.highestHigh(bars, start, last);
        BigDecimal consolidationLow = IndicatorMath.lowestLow(bars, start, last);
        BigDecimal range = consolidationHigh.subtract(consolidationLow);
        if (range.signum() <= 0 || range.compareTo(consolidationHigh.multiply(MAX_CONSOLIDATION_RANGE)) > 0)
            return Optional.empty();
        for (int i = start; i < last; i++) {
            double sma = SwingIndicators.sma(bars, i, TREND_PERIOD);
            if (!Double.isFinite(sma) || bars.get(i).low().doubleValue() <= sma) return Optional.empty();
        }
        BigDecimal earlierHigh = IndicatorMath.highestHigh(bars, start - 1, last - 1);
        if (bars.get(last - 1).close().compareTo(earlierHigh) > 0
                || latest.close().compareTo(consolidationHigh) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(consolidationLow) <= 0
                || BigDecimal.valueOf(latest.volume()).compareTo(IndicatorMath.averageVolume(bars, start, last)) < 0)
            return Optional.empty();
        BigDecimal stop = consolidationLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("RISING_20_BAR_SMA", "FIVE_BAR_CONSOLIDATION_ABOVE_SMA", "CONSOLIDATION_RANGE_AT_MOST_1_5_PERCENT", "FRESH_CONSOLIDATION_BREAKOUT", "PRIOR_VOLUME_CONFIRMED", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
