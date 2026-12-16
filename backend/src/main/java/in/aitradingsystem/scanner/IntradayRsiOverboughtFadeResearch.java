package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.time.Instant;

/**
 * STR-037 intraday research prototype: fresh Wilder RSI(14) cross below 70
 * with bearish price confirmation. Standalone typed bearish observation: ScanCandidate
 * has no explicit direction field, so this must not enter the existing long-only scanner.
 */
public final class IntradayRsiOverboughtFadeResearch {
    public static final String NAME = "INTRADAY_RSI_OVERBOUGHT_FADE_RESEARCH_V1";
    private static final int RSI_PERIOD = 14;
    private static final int STOP_LOOKBACK = 5;
    private static final int WARMUP = 30;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    /** A research observation only, explicitly bearish and not convertible to an executable order. */
    public record BearishObservation(long instrumentId, String tradingSymbol, String exchange,
            String interval, String strategy, BigDecimal referencePrice,
            BigDecimal invalidationAbove, BigDecimal hypotheticalTargetBelow, Instant candleTime,
            double previousRsi, double currentRsi, List<String> reasons) {
        public BearishObservation { reasons = List.copyOf(reasons); }
    }

    public Optional<BearishObservation> evaluate(ScanContext context) {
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
        var pair = SwingIndicators.rsiPair(bars, last, RSI_PERIOD);
        double previousRsi = pair.previous();
        double currentRsi = pair.current();
        if (!Double.isFinite(previousRsi) || !Double.isFinite(currentRsi)
                || !(previousRsi >= 70.0 && currentRsi < 70.0 && currentRsi >= 50.0)
                || latest.close().compareTo(bars.get(last - 1).close()) >= 0
                || latest.close().compareTo(latest.open()) >= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.highestHigh(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.UP);
        BigDecimal risk = stop.subtract(latest.close());
        if (risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().subtract(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.signum() <= 0 || target.compareTo(latest.close()) >= 0) return Optional.empty();
        return Optional.of(new BearishObservation(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, latest.close(), stop, target, latest.candleTime(), previousRsi, currentRsi,
                List.of("FRESH_RSI14_CROSS_BELOW_70", "RSI14_AT_LEAST_50", "BEARISH_CLOSE",
                        "COMPLETE_SESSION_PREFIX", "BEARISH_RESEARCH_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
