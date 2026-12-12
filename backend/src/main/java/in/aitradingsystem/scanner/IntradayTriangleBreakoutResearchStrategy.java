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
 * STR-031 intraday symmetrical triangle research prototype: three consecutive
 * four-bar blocks with lower highs, higher lows and contracting ranges. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayTriangleBreakoutResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_TRIANGLE_BREAKOUT_RESEARCH_V1";
    private static final int BLOCK = 4;
    private static final int WARMUP = 3 * BLOCK + 1;
    private static final BigDecimal MAX_FINAL_WIDTH_RATIO = new BigDecimal("0.60");
    private static final BigDecimal MIN_VOLUME_MULTIPLE = new BigDecimal("1.5");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Triangle Breakout (research)",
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
        int start = last - 3 * BLOCK;
        BigDecimal firstHigh = IndicatorMath.highestHigh(bars, start, start + BLOCK);
        BigDecimal middleHigh = IndicatorMath.highestHigh(bars, start + BLOCK, start + 2 * BLOCK);
        BigDecimal finalHigh = IndicatorMath.highestHigh(bars, start + 2 * BLOCK, last);
        BigDecimal firstLow = IndicatorMath.lowestLow(bars, start, start + BLOCK);
        BigDecimal middleLow = IndicatorMath.lowestLow(bars, start + BLOCK, start + 2 * BLOCK);
        BigDecimal finalLow = IndicatorMath.lowestLow(bars, start + 2 * BLOCK, last);
        BigDecimal firstWidth = firstHigh.subtract(firstLow);
        BigDecimal finalWidth = finalHigh.subtract(finalLow);
        if (firstHigh.compareTo(middleHigh) <= 0 || middleHigh.compareTo(finalHigh) <= 0
                || firstLow.compareTo(middleLow) >= 0 || middleLow.compareTo(finalLow) >= 0
                || finalWidth.signum() <= 0
                || finalWidth.compareTo(firstWidth.multiply(MAX_FINAL_WIDTH_RATIO)) > 0)
            return Optional.empty();
        // Both the preceding comparison and the current ceiling exclude their own signal bar.
        BigDecimal previousCeiling = IndicatorMath.highestHigh(bars, last - BLOCK - 1, last - 1);
        BigDecimal volumeSum = BigDecimal.ZERO;
        for (int i = last - BLOCK; i < last; i++)
            volumeSum = volumeSum.add(BigDecimal.valueOf(bars.get(i).volume()));
        if (bars.get(last - 1).close().compareTo(previousCeiling) > 0
                || latest.close().compareTo(finalHigh) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(finalLow) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(BLOCK))
                    .compareTo(volumeSum.multiply(MIN_VOLUME_MULTIPLE)) < 0) return Optional.empty();
        BigDecimal stop = finalLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("THREE_BLOCK_DESCENDING_HIGHS", "THREE_BLOCK_ASCENDING_LOWS", "FINAL_WIDTH_AT_MOST_60_PERCENT", "FRESH_CLOSE_ABOVE_TRIANGLE_CEILING", "VOLUME_AT_LEAST_1_5X_FINAL_BLOCK_MEAN", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
