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

/** STR-045 intraday research prototype: recovery from a 3% discount to a causal preceding-window SMA20. No automatic registration or execution authority. */
public final class IntradayDistanceMaReversionResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_DISTANCE_MA_REVERSION_RESEARCH_V1";
    private static final int WARMUP = 22;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Distance-from-MA Reversion (research)",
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

        BigDecimal previousSum = BigDecimal.ZERO;
        BigDecimal currentSum = BigDecimal.ZERO;
        for (int i = last - 21; i < last - 1; i++) previousSum = previousSum.add(bars.get(i).close());
        for (int i = last - 20; i < last; i++) currentSum = currentSum.add(bars.get(i).close());
        BigDecimal twenty = BigDecimal.valueOf(20);
        BigDecimal previousScaled = bars.get(last - 1).close().multiply(twenty);
        BigDecimal currentScaled = latest.close().multiply(twenty);
        if (previousScaled.compareTo(previousSum.multiply(new BigDecimal("0.97"))) > 0
                || currentScaled.compareTo(currentSum.multiply(new BigDecimal("0.97"))) <= 0
                || currentScaled.compareTo(currentSum.multiply(new BigDecimal("0.99"))) > 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0
                || latest.low().compareTo(bars.get(last - 1).low()) <= 0) return Optional.empty();
        BigDecimal stop = latest.low().setScale(2, RoundingMode.DOWN);
        BigDecimal target = currentSum.divide(twenty, 2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0 || target.subtract(latest.close()).compareTo(risk) < 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("PRIOR_CLOSE_AT_LEAST_3_PERCENT_BELOW_SMA20", "RECOVERY_1_TO_3_PERCENT_BELOW_PRIOR_SMA20", "BULLISH_HIGHER_LOW", "PRIOR_SMA20_TARGET_AT_LEAST_1R", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
