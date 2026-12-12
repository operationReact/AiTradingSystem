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
 * STR-006 intraday research prototype using a shortened Ichimoku cloud (6,13,26)
 * with 13-bar displacement, since standard 9,26,52/26 needs more than one NSE session. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayIchimokuResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_ICHIMOKU_CLOUD_RESEARCH_V1";
    private static final int TENKAN = 6;
    private static final int KIJUN = 13;
    private static final int SPAN_B = 26;
    private static final int DISPLACEMENT = 13;
    private static final int WARMUP = SPAN_B + DISPLACEMENT + 1;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Ichimoku Cloud (research)",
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
        double previousTop = cloudTop(bars, last - 1);
        double top = cloudTop(bars, last);
        if (!Double.isFinite(previousTop) || !Double.isFinite(top)
                || !(bars.get(last - 1).close().doubleValue() <= previousTop
                && latest.close().doubleValue() > top)) return Optional.empty();
        double kijun = SwingRuleIndicators.midpoint(bars, last, KIJUN);
        if (!Double.isFinite(kijun)) return Optional.empty();
        BigDecimal stop = BigDecimal.valueOf(kijun).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("CLOSE_CROSSED_ABOVE_ICHIMOKU_CLOUD", "DISPLACED_CLOUD_CAUSAL", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    /** Cloud displayed at t uses only OHLC data ending at t minus displacement. */
    static double cloudTop(List<MarketCandle> bars, int t) {
        int end = t - DISPLACEMENT;
        double a = (SwingRuleIndicators.midpoint(bars, end, TENKAN)
                + SwingRuleIndicators.midpoint(bars, end, KIJUN)) / 2.0;
        double b = SwingRuleIndicators.midpoint(bars, end, SPAN_B);
        return Math.max(a, b);
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
