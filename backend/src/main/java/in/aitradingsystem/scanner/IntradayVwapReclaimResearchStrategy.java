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
 * STR-039 intraday research prototype: reclaim session VWAP after three below-VWAP closes,
 * target the prior intraday high; candle typical-price proxy, not trade-level VWAP. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayVwapReclaimResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_VWAP_RECLAIM_RESEARCH_V1";
    private static final int VOLUME_LOOKBACK = 5;
    private static final int WARMUP = 12;
    private static final BigDecimal MAX_EXTENSION = new BigDecimal("0.005");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday VWAP Reclaim (research)",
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
        for (int i = last - 3; i < last; i++) {
            if (bars.get(i).close().compareTo(anchoredVwap(bars, i)) >= 0) return Optional.empty();
        }
        BigDecimal currentVwap = anchoredVwap(bars, last);
        BigDecimal extension = latest.close().subtract(currentVwap);
        if (extension.signum() <= 0 || extension.compareTo(currentVwap.multiply(MAX_EXTENSION)) > 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0
                || latest.low().compareTo(currentVwap) > 0) return Optional.empty();
        BigDecimal volumeSum = BigDecimal.ZERO;
        for (int i = last - VOLUME_LOOKBACK; i < last; i++) volumeSum = volumeSum.add(BigDecimal.valueOf(bars.get(i).volume()));
        if (BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(VOLUME_LOOKBACK)).compareTo(volumeSum) < 0)
            return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - 3, last + 1).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        BigDecimal target = IndicatorMath.highestHigh(bars, 0, last).setScale(2, RoundingMode.DOWN);
        if (stop.signum() <= 0 || risk.signum() <= 0 || target.subtract(latest.close()).compareTo(risk) < 0)
            return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("THREE_CLOSES_BELOW_SESSION_VWAP", "BULLISH_VWAP_RECLAIM_WITHIN_0_5_PERCENT", "PRIOR_VOLUME_CONFIRMED", "PRIOR_SESSION_HIGH_TARGET_AT_LEAST_1R", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    /** Candle typical-price VWAP from session open through the inclusive index. */
    static BigDecimal anchoredVwap(List<MarketCandle> bars, int endInclusive) {
        BigDecimal weightedSum = BigDecimal.ZERO;
        BigDecimal volumeSum = BigDecimal.ZERO;
        for (int i = 0; i <= endInclusive; i++) {
            MarketCandle b = bars.get(i);
            BigDecimal volume = BigDecimal.valueOf(b.volume());
            weightedSum = weightedSum.add(b.high().add(b.low()).add(b.close()).multiply(volume));
            volumeSum = volumeSum.add(volume);
        }
        return weightedSum.divide(volumeSum.multiply(BigDecimal.valueOf(3)), 12, RoundingMode.HALF_UP);
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
