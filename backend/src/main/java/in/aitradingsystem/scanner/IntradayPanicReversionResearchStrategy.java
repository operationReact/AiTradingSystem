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

/** STR-046 intraday research prototype: bullish recovery from a high-volume downside range shock, using observable candles only. No automatic registration or execution authority. */
public final class IntradayPanicReversionResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_PANIC_REVERSION_RESEARCH_V1";
    private static final int WARMUP = 12;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Reversion after Panic (research)",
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

        MarketCandle panic = bars.get(last - 1);
        BigDecimal range = panic.high().subtract(panic.low());
        BigDecimal rangeSum = BigDecimal.ZERO;
        BigDecimal volumeSum = BigDecimal.ZERO;
        int start = last - 11;
        for (int i = start; i < last - 1; i++) {
            rangeSum = rangeSum.add(bars.get(i).high().subtract(bars.get(i).low()));
            volumeSum = volumeSum.add(BigDecimal.valueOf(bars.get(i).volume()));
        }
        BigDecimal ten = BigDecimal.TEN;
        if (rangeSum.signum() <= 0 || range.multiply(ten).compareTo(rangeSum.multiply(BigDecimal.TWO)) < 0
                || BigDecimal.valueOf(panic.volume()).multiply(ten).compareTo(volumeSum.multiply(BigDecimal.TWO)) < 0
                || panic.open().subtract(panic.close()).compareTo(range.multiply(new BigDecimal("0.60"))) < 0
                || panic.close().compareTo(IndicatorMath.lowestLow(bars, start, last - 1)) >= 0
                || latest.close().multiply(BigDecimal.TWO).compareTo(panic.high().add(panic.low())) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.close().compareTo(panic.close()) <= 0
                || latest.low().compareTo(panic.low()) <= 0
                || BigDecimal.valueOf(latest.volume()).multiply(ten).compareTo(volumeSum) < 0)
            return Optional.empty();
        BigDecimal stop = latest.low().setScale(2, RoundingMode.DOWN);
        BigDecimal target = bars.get(last - 2).close().setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0 || target.subtract(latest.close()).compareTo(risk) < 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("PANIC_RANGE_AT_LEAST_2X_PRIOR_MEAN", "PANIC_VOLUME_AT_LEAST_2X_PRIOR_MEAN", "FRESH_BULLISH_RECOVERY_ABOVE_PANIC_MIDPOINT", "PRE_SHOCK_CLOSE_TARGET_AT_LEAST_1R", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
