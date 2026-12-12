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
 * STR-032 intraday cup-and-handle research prototype: a fixed 13-bar rounded cup,
 * four-bar shallow handle and a volume-confirmed close above both rims. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayCupHandleResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_CUP_HANDLE_RESEARCH_V1";
    private static final int CUP = 13;
    private static final int HANDLE = 4;
    private static final int WARMUP = CUP + HANDLE + 1;
    private static final BigDecimal RIM_TOLERANCE = new BigDecimal("0.01");
    private static final BigDecimal MIN_DEPTH = new BigDecimal("0.02");
    private static final BigDecimal MAX_DEPTH = new BigDecimal("0.15");
    private static final BigDecimal MAX_HANDLE_DEPTH = new BigDecimal("0.50");
    private static final BigDecimal MIN_HANDLE_DEPTH = new BigDecimal("0.10");
    private static final BigDecimal MIN_VOLUME_MULTIPLE = new BigDecimal("1.5");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Cup and Handle (research)",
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
        int right = last - HANDLE - 1;
        int left = right - CUP + 1;
        BigDecimal leftRim = bars.get(left).high();
        BigDecimal rightRim = bars.get(right).high();
        BigDecimal rim = leftRim.max(rightRim);
        BigDecimal floor = IndicatorMath.lowestLow(bars, left, right + 1);
        BigDecimal depth = rim.subtract(floor);
        if (leftRim.subtract(rightRim).abs().compareTo(rim.multiply(RIM_TOLERANCE)) > 0
                || depth.compareTo(rim.multiply(MIN_DEPTH)) < 0
                || depth.compareTo(rim.multiply(MAX_DEPTH)) > 0
                || IndicatorMath.highestHigh(bars, left + 1, right).compareTo(rim) >= 0)
            return Optional.empty();
        // Require distinct descending/ascending arms and a broad three-bar bottom.
        for (int i = left + 1; i <= left + 5; i++) {
            if (bars.get(i).close().compareTo(bars.get(i - 1).close()) >= 0) return Optional.empty();
        }
        for (int i = left + 8; i <= right; i++) {
            if (bars.get(i).close().compareTo(bars.get(i - 1).close()) <= 0) return Optional.empty();
        }
        for (int i = left + 5; i <= left + 7; i++) {
            if (bars.get(i).close().subtract(floor).compareTo(depth.multiply(new BigDecimal("0.20"))) > 0)
                return Optional.empty();
        }
        BigDecimal handleHigh = IndicatorMath.highestHigh(bars, right + 1, last);
        BigDecimal handleLow = IndicatorMath.lowestLow(bars, right + 1, last);
        BigDecimal retracement = rightRim.subtract(handleLow);
        if (handleHigh.compareTo(rim) >= 0
                || retracement.compareTo(depth.multiply(MIN_HANDLE_DEPTH)) < 0
                || retracement.compareTo(depth.multiply(MAX_HANDLE_DEPTH)) > 0) return Optional.empty();
        BigDecimal cupVolume = BigDecimal.ZERO;
        BigDecimal handleVolume = BigDecimal.ZERO;
        for (int i = left; i <= right; i++) cupVolume = cupVolume.add(BigDecimal.valueOf(bars.get(i).volume()));
        for (int i = right + 1; i < last; i++) handleVolume = handleVolume.add(BigDecimal.valueOf(bars.get(i).volume()));
        if (handleVolume.multiply(BigDecimal.valueOf(CUP)).compareTo(cupVolume.multiply(BigDecimal.valueOf(HANDLE))) >= 0
                || latest.close().compareTo(rim) <= 0 || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(handleLow) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(HANDLE))
                    .compareTo(handleVolume.multiply(MIN_VOLUME_MULTIPLE)) < 0) return Optional.empty();
        BigDecimal stop = handleLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("ROUNDED_13_BAR_CUP", "RIMS_WITHIN_1_PERCENT", "HANDLE_RETRACE_10_TO_50_PERCENT", "HANDLE_VOLUME_CONTRACTION", "FRESH_CLOSE_ABOVE_CUP_RIMS", "VOLUME_AT_LEAST_1_5X_HANDLE_MEAN", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
