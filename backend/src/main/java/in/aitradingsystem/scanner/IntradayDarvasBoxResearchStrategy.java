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
 * STR-029 intraday Darvas-style research prototype: a new ten-bar high followed
 * by three lower highs, a confirmed box floor, and a volume-supported close above the box. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayDarvasBoxResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_DARVAS_BOX_RESEARCH_V1";
    private static final int LOOKBACK = 10;
    private static final int CONFIRM = 3;
    private static final int MAX_BOX_AGE = 20;
    private static final int WARMUP = LOOKBACK + 2 * CONFIRM + 2;
    private static final BigDecimal MIN_VOLUME_MULTIPLE = new BigDecimal("1.5");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Darvas Box (research)",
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
        // Most recent new high before the signal; never fall back to an obsolete box.
        int topIndex = -1;
        for (int i = last - 1; i >= Math.max(LOOKBACK, last - MAX_BOX_AGE); i--) {
            if (bars.get(i).high().compareTo(IndicatorMath.highestHigh(bars, i - LOOKBACK, i)) > 0) {
                topIndex = i;
                break;
            }
        }
        if (topIndex < 0 || last - topIndex < 2 * CONFIRM + 1) return Optional.empty();
        BigDecimal top = bars.get(topIndex).high();
        for (int i = topIndex + 1; i < last; i++) {
            int comparison = bars.get(i).high().compareTo(top);
            if (comparison > 0 || (i <= topIndex + CONFIRM && comparison == 0)) return Optional.empty();
        }
        // Confirm the unique floor after the top seed; its three right bars must predate the signal.
        int floorIndex = topIndex + 1;
        for (int i = floorIndex + 1; i < last; i++) {
            if (bars.get(i).low().compareTo(bars.get(floorIndex).low()) < 0) floorIndex = i;
        }
        if (floorIndex + CONFIRM >= last) return Optional.empty();
        BigDecimal floor = bars.get(floorIndex).low();
        for (int i = topIndex + 1; i < last; i++) {
            if (i != floorIndex && bars.get(i).low().compareTo(floor) <= 0) return Optional.empty();
        }
        BigDecimal volumeSum = BigDecimal.ZERO;
        for (int i = last - LOOKBACK; i < last; i++) volumeSum = volumeSum.add(BigDecimal.valueOf(bars.get(i).volume()));
        if (latest.close().compareTo(top) <= 0 || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(floor) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(LOOKBACK))
                    .compareTo(volumeSum.multiply(MIN_VOLUME_MULTIPLE)) < 0) return Optional.empty();
        BigDecimal stop = floor.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("DARVAS_CONFIRMED_BOX_TOP", "DARVAS_CONFIRMED_BOX_FLOOR", "FRESH_CLOSE_ABOVE_BOX", "VOLUME_AT_LEAST_1_5X_PRIOR_MEAN", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
