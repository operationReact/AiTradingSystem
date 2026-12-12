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
 * STR-011 intraday research prototype: fresh close cross above rising session-open
 * anchored VWAP, with volume confirmation; candle typical-price proxy, not trade-level VWAP. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayAnchoredVwapResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_ANCHORED_VWAP_RESEARCH_V1";
    private static final int VOLUME_LOOKBACK = 10;
    private static final int WARMUP = 21;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Anchored VWAP Trend (research)",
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
        MarketCandle previous = bars.get(last - 1);
        BigDecimal previousVwap = anchoredVwap(bars, last - 1);
        BigDecimal currentVwap = anchoredVwap(bars, last);
        if (previous.close().compareTo(previousVwap) > 0
                || latest.close().compareTo(currentVwap) <= 0
                || currentVwap.compareTo(previousVwap) <= 0) return Optional.empty();
        BigDecimal baselineVolume = IndicatorMath.averageVolume(bars, last - VOLUME_LOOKBACK, last);
        if (BigDecimal.valueOf(latest.volume()).compareTo(baselineVolume) < 0) return Optional.empty();
        BigDecimal stop = currentVwap.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_CLOSE_ABOVE_SESSION_ANCHORED_VWAP", "RISING_ANCHORED_VWAP", "PRIOR_VOLUME_CONFIRMED", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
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
