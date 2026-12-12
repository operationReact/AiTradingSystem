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
 * STR-030 intraday bullish flag research prototype: five rising closes, four descending
 * pullback candles with lower volume, then a fresh close above the flag high. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayFlagBreakoutResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_FLAG_BREAKOUT_RESEARCH_V1";
    private static final int POLE_BARS = 5;
    private static final int FLAG_BARS = 4;
    private static final int WARMUP = POLE_BARS + FLAG_BARS + 2;
    private static final BigDecimal MIN_POLE_GAIN = new BigDecimal("0.02");
    private static final BigDecimal MIN_RETRACE = new BigDecimal("0.10");
    private static final BigDecimal MAX_RETRACE = new BigDecimal("0.50");
    private static final BigDecimal MIN_VOLUME_MULTIPLE = new BigDecimal("1.5");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Flag Breakout (research)",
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
        int poleEnd = last - FLAG_BARS - 1;
        int poleStart = poleEnd - POLE_BARS;
        BigDecimal base = bars.get(poleStart).close();
        BigDecimal peak = bars.get(poleEnd).close();
        BigDecimal gain = peak.subtract(base);
        if (gain.compareTo(base.multiply(MIN_POLE_GAIN)) < 0) return Optional.empty();
        BigDecimal poleVolume = BigDecimal.ZERO;
        for (int i = poleStart + 1; i <= poleEnd; i++) {
            if (bars.get(i).close().compareTo(bars.get(i - 1).close()) <= 0) return Optional.empty();
            poleVolume = poleVolume.add(BigDecimal.valueOf(bars.get(i).volume()));
        }
        BigDecimal flagVolume = BigDecimal.ZERO;
        for (int i = poleEnd + 1; i < last; i++) {
            MarketCandle current = bars.get(i), previous = bars.get(i - 1);
            if (current.high().compareTo(previous.high()) >= 0 || current.low().compareTo(previous.low()) >= 0
                    || current.close().compareTo(previous.close()) >= 0) return Optional.empty();
            flagVolume = flagVolume.add(BigDecimal.valueOf(current.volume()));
        }
        BigDecimal flagHigh = IndicatorMath.highestHigh(bars, poleEnd + 1, last);
        BigDecimal flagLow = IndicatorMath.lowestLow(bars, poleEnd + 1, last);
        BigDecimal retracement = peak.subtract(flagLow);
        if (retracement.compareTo(gain.multiply(MIN_RETRACE)) < 0
                || retracement.compareTo(gain.multiply(MAX_RETRACE)) > 0
                || flagVolume.multiply(BigDecimal.valueOf(POLE_BARS))
                    .compareTo(poleVolume.multiply(BigDecimal.valueOf(FLAG_BARS))) >= 0) return Optional.empty();
        if (latest.close().compareTo(flagHigh) <= 0 || latest.close().compareTo(latest.open()) <= 0
                || latest.low().compareTo(flagLow) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(BigDecimal.valueOf(FLAG_BARS))
                    .compareTo(flagVolume.multiply(MIN_VOLUME_MULTIPLE)) < 0) return Optional.empty();
        BigDecimal stop = flagLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FIVE_BAR_POLE_GAIN_AT_LEAST_2_PERCENT", "FOUR_BAR_DESCENDING_FLAG", "FLAG_RETRACE_10_TO_50_PERCENT", "FLAG_VOLUME_CONTRACTION", "FRESH_CLOSE_ABOVE_FLAG_HIGH", "VOLUME_AT_LEAST_1_5X_FLAG_MEAN", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
