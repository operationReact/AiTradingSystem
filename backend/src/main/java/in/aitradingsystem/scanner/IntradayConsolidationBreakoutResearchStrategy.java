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
 * STR-028 intraday research prototype: fresh breakout after a narrow ten-bar range
 * and range contraction relative to the preceding ten bars. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayConsolidationBreakoutResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_CONSOLIDATION_BREAKOUT_RESEARCH_V1";
    private static final int LOOKBACK = 10;
    private static final int WARMUP = 2 * LOOKBACK + 1;
    private static final BigDecimal MAX_CONSOLIDATION_RANGE = new BigDecimal("0.01");
    private static final BigDecimal MAX_RANGE_RATIO = new BigDecimal("0.65");
    private static final BigDecimal MIN_VOLUME_MULTIPLE = new BigDecimal("1.5");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Consolidation Breakout (research)",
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
        BigDecimal consolidationHigh = IndicatorMath.highestHigh(bars, start, last);
        BigDecimal consolidationLow = IndicatorMath.lowestLow(bars, start, last);
        BigDecimal range = consolidationHigh.subtract(consolidationLow);
        if (range.signum() <= 0 || range.compareTo(consolidationHigh.multiply(MAX_CONSOLIDATION_RANGE)) > 0)
            return Optional.empty();
        BigDecimal earlierRangeSum = BigDecimal.ZERO;
        BigDecimal rangeSum = BigDecimal.ZERO;
        BigDecimal volumeSum = BigDecimal.ZERO;
        for (int i = start - LOOKBACK; i < start; i++) {
            earlierRangeSum = earlierRangeSum.add(bars.get(i).high().subtract(bars.get(i).low()));
        }
        for (int i = start; i < last; i++) {
            rangeSum = rangeSum.add(bars.get(i).high().subtract(bars.get(i).low()));
            volumeSum = volumeSum.add(BigDecimal.valueOf(bars.get(i).volume()));
        }
        if (earlierRangeSum.signum() <= 0 || rangeSum.signum() <= 0
                || rangeSum.compareTo(earlierRangeSum.multiply(MAX_RANGE_RATIO)) > 0) return Optional.empty();
        BigDecimal earlierHigh = IndicatorMath.highestHigh(bars, start - 1, last - 1);
        if (bars.get(last - 1).close().compareTo(earlierHigh) > 0
                || latest.close().compareTo(consolidationHigh) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(consolidationLow) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(LOOKBACK))
                    .compareTo(volumeSum.multiply(MIN_VOLUME_MULTIPLE)) < 0) return Optional.empty();
        BigDecimal stop = consolidationLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("TEN_BAR_RANGE_AT_MOST_1_PERCENT", "RANGE_CONTRACTION_AT_MOST_65_PERCENT", "FRESH_CONSOLIDATION_BREAKOUT", "VOLUME_AT_LEAST_1_5X_CONSOLIDATION_MEAN", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
