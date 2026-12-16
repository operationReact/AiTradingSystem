package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * STR-002 research prototype: fresh bullish EMA(8)/EMA(21) cross on completed
 * NSE five-minute cash-equity candles. Deliberately not a Spring component:
 * registration, source custody, replay and certification are separate gates.
 */
public final class EmaCrossResearchStrategy implements ScannerStrategy {
    public static final String NAME = "EMA_CROSS_RESEARCH_V1";
    private static final int WARMUP = 35;
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal FAST_ALPHA = BigDecimal.TWO.divide(BigDecimal.valueOf(9), MC);
    private static final BigDecimal SLOW_ALPHA = BigDecimal.TWO.divide(BigDecimal.valueOf(22), MC);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final LocalTime OPEN = LocalTime.of(9, 15);
    private static final LocalTime CLOSE = LocalTime.of(15, 30);
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "EMA Cross (research)",
                Set.of(HistoricalCandleInterval.FIVE_MINUTE), WARMUP,
                TradingStyle.INTRADAY, true, "HEALTHY", true, false);
    }

    @Override public Optional<ScanCandidate> evaluate(ScanContext context) {
        if (context == null || !"NSE".equals(context.exchange())
                || !"FIVE_MINUTE".equals(context.interval())) return Optional.empty();
        var all = context.candles();
        if (all.isEmpty()) return Optional.empty();
        var latest = all.getLast();
        var date = latest.candleTime().atZone(INDIA).toLocalDate();
        var bars = all.stream().filter(b -> b.candleTime().atZone(INDIA).toLocalDate().equals(date)).toList();
        var open = date.atTime(OPEN).atZone(INDIA).toInstant();
        var close = date.atTime(CLOSE).atZone(INDIA).toInstant();
        // A fixed session-open seed makes the EMA independent of earlier sessions.
        if (bars.size() < WARMUP || bars.size() > 75
                || context.evaluatedAt().isBefore(latest.candleTime().plus(BAR))
                || !context.evaluatedAt().isBefore(close)
                || !context.evaluatedAt().isBefore(latest.candleTime().plus(BAR.multipliedBy(2)))) {
            return Optional.empty();
        }
        for (int i = 0; i < bars.size(); i++) {
            MarketCandle b = bars.get(i);
            if (b.instrumentId() != context.instrumentId()
                    || !context.exchange().equals(b.exchange())
                    || !context.tradingSymbol().equals(b.tradingSymbol())
                    || !context.interval().equals(b.interval())
                    || !open.plus(BAR.multipliedBy(i)).equals(b.candleTime())
                    || b.volume() <= 0 || !validPrices(b)) return Optional.empty();
        }
        BigDecimal fast = bars.getFirst().close(), slow = fast;
        BigDecimal priorFast = fast, priorSlow = slow;
        for (int i = 1; i < bars.size(); i++) {
            priorFast = fast;
            priorSlow = slow;
            var price = bars.get(i).close();
            fast = ema(fast, price, FAST_ALPHA);
            slow = ema(slow, price, SLOW_ALPHA);
        }
        if (priorFast.compareTo(priorSlow) > 0 || fast.compareTo(slow) <= 0) return Optional.empty();
        BigDecimal stop = latest.low().min(bars.get(bars.size() - 2).low()).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        double separation = fast.subtract(slow).divide(slow, MC).doubleValue();
        double score = IndicatorMath.clamp01(0.55 + Math.min(0.35, separation * 20));
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, score, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_EMA_8_ABOVE_21_CROSS", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static BigDecimal ema(BigDecimal prior, BigDecimal price, BigDecimal alpha) {
        return prior.add(price.subtract(prior, MC).multiply(alpha, MC), MC);
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0;
    }
}
