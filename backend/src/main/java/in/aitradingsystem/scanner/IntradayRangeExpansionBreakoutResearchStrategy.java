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
 * STR-034 intraday research prototype: fresh close above the prior ten-bar high
 * with candle-range expansion and a strong bullish close. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayRangeExpansionBreakoutResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_RANGE_EXPANSION_BREAKOUT_RESEARCH_V1";
    private static final int LOOKBACK = 10;
    private static final int WARMUP = LOOKBACK + 2;
    private static final BigDecimal MIN_BODY_RATIO = new BigDecimal("0.50");
    private static final BigDecimal MAX_UPPER_WICK_RATIO = new BigDecimal("0.25");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Range Expansion Breakout (research)",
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
        int start = last - LOOKBACK;
        BigDecimal priorHigh = IndicatorMath.highestHigh(bars, start, last);
        BigDecimal previousHigh = IndicatorMath.highestHigh(bars, start - 1, last - 1);
        BigDecimal range = latest.high().subtract(latest.low());
        BigDecimal body = latest.close().subtract(latest.open());
        BigDecimal rangeSum = BigDecimal.ZERO;
        BigDecimal maxRange = BigDecimal.ZERO;
        for (int i = start; i < last; i++) {
            BigDecimal r = bars.get(i).high().subtract(bars.get(i).low());
            rangeSum = rangeSum.add(r);
            maxRange = maxRange.max(r);
        }
        if (rangeSum.signum() <= 0 || range.compareTo(maxRange) <= 0
                || range.multiply(BigDecimal.valueOf(LOOKBACK)).compareTo(rangeSum.multiply(BigDecimal.TWO)) < 0
                || bars.get(last - 1).close().compareTo(previousHigh) > 0
                || latest.close().compareTo(priorHigh) <= 0
                || body.compareTo(range.multiply(MIN_BODY_RATIO)) < 0
                || latest.high().subtract(latest.close()).compareTo(range.multiply(MAX_UPPER_WICK_RATIO)) > 0)
            return Optional.empty();
        BigDecimal stop = latest.low().setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("RANGE_AT_LEAST_2X_PRIOR_10_BAR_MEAN", "RANGE_ABOVE_PRIOR_10_BAR_MAX", "FRESH_CLOSE_ABOVE_PRIOR_10_BAR_HIGH", "BULLISH_BODY_AT_LEAST_HALF_RANGE", "CLOSE_IN_UPPER_QUARTILE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
