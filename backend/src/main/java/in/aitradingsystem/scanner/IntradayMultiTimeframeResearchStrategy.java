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
 * STR-009 intraday research prototype: fresh five-minute SMA(5,10) cross
 * aligned with completed fifteen-minute SMA(3,8) trend, derived from the same session-local candles. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayMultiTimeframeResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_MTF_ALIGNMENT_RESEARCH_V1";
    private static final int FAST = 5;
    private static final int SLOW = 10;
    private static final int HIGHER_FAST = 3;
    private static final int HIGHER_SLOW = 8;
    private static final int GROUP = 3;
    private static final int WARMUP = HIGHER_SLOW * GROUP;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Multi-Timeframe Trend Alignment (research)",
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
        double previousFast = SwingIndicators.sma(bars, last - 1, FAST);
        double previousSlow = SwingIndicators.sma(bars, last - 1, SLOW);
        double fast = SwingIndicators.sma(bars, last, FAST);
        double slow = SwingIndicators.sma(bars, last, SLOW);
        if (!Double.isFinite(previousFast) || !Double.isFinite(previousSlow)
                || !Double.isFinite(fast) || !Double.isFinite(slow)
                || !(previousFast <= previousSlow && fast > slow)) return Optional.empty();
        List<BigDecimal> higher = completedHigherCloses(bars);
        if (higher.size() < HIGHER_SLOW) return Optional.empty();
        BigDecimal higherFast = tailSum(higher, HIGHER_FAST);
        BigDecimal higherSlow = tailSum(higher, HIGHER_SLOW);
        // Compare sums cross-multiplied to avoid division and rounding ambiguity.
        if (higherFast.multiply(BigDecimal.valueOf(HIGHER_SLOW))
                .compareTo(higherSlow.multiply(BigDecimal.valueOf(HIGHER_FAST))) <= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - FAST + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_5M_SMA5_ABOVE_SMA10", "COMPLETED_15M_SMA3_ABOVE_SMA8", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    /** A complete 15-minute group ends at the third validated five-minute candle. */
    static List<BigDecimal> completedHigherCloses(List<MarketCandle> bars) {
        var result = new java.util.ArrayList<BigDecimal>();
        for (int i = GROUP - 1; i < bars.size(); i += GROUP) result.add(bars.get(i).close());
        return List.copyOf(result);
    }

    private static BigDecimal tailSum(List<BigDecimal> values, int count) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = values.size() - count; i < values.size(); i++) sum = sum.add(values.get(i));
        return sum;
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
