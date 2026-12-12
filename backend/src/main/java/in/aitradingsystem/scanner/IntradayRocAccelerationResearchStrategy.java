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
 * STR-015 intraday research prototype: positive 12-bar ROC and fresh acceleration
 * above 0.20 percentage points per completed bar, with rising close confirmation. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayRocAccelerationResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_ROC_ACCELERATION_RESEARCH_V1";
    private static final int ROC_PERIOD = 12;
    private static final int STOP_LOOKBACK = 5;
    private static final int WARMUP = 15;
    private static final BigDecimal MIN_ROC = new BigDecimal("0.005");
    private static final BigDecimal MIN_ACCELERATION = new BigDecimal("0.002");
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday ROC Acceleration (research)",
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
        BigDecimal earlierRoc = roc(bars, last - 2);
        BigDecimal previousRoc = roc(bars, last - 1);
        BigDecimal currentRoc = roc(bars, last);
        BigDecimal previousAcceleration = previousRoc.subtract(earlierRoc);
        BigDecimal acceleration = currentRoc.subtract(previousRoc);
        if (currentRoc.compareTo(MIN_ROC) < 0
                || previousAcceleration.compareTo(MIN_ACCELERATION) >= 0
                || acceleration.compareTo(MIN_ACCELERATION) < 0
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("POSITIVE_12_BAR_ROC_AT_LEAST_0_5_PERCENT", "FRESH_ROC_ACCELERATION_AT_LEAST_0_2_PP", "RISING_CLOSE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    /** Fractional return, not percent units; read only the current and trailing close. */
    static BigDecimal roc(List<MarketCandle> bars, int index) {
        BigDecimal base = bars.get(index - ROC_PERIOD).close();
        return bars.get(index).close().subtract(base).divide(base, 12, RoundingMode.HALF_UP);
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
