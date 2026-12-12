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
 * STR-022 intraday research prototype: fresh True Strength Index(25,13)
 * crossover above its 7-period EMA signal, with positive TSI and rising close. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayTsiMomentumResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_TSI_MOMENTUM_RESEARCH_V1";
    private static final int LONG_PERIOD = 25;
    private static final int SHORT_PERIOD = 13;
    private static final int SIGNAL_PERIOD = 7;
    private static final int STOP_LOOKBACK = 5;
    private static final int WARMUP = 50;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday TSI Momentum (research)",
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
        TsiPoint previous = tsi(bars, last - 1);
        TsiPoint current = tsi(bars, last);
        if (!Double.isFinite(previous.value()) || !Double.isFinite(previous.signal())
                || !Double.isFinite(current.value()) || !Double.isFinite(current.signal())
                || !(previous.value() <= previous.signal() && current.value() > current.signal()
                     && current.value() > 0.0 && current.value() > previous.value())
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_TSI_CROSS_ABOVE_SIGNAL", "POSITIVE_RISING_TSI", "RISING_CLOSE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    record TsiPoint(double value, double signal) {}

    /** SMA-seeded EMA twice on signed and absolute changes. Zero movement is neutral TSI. */
    static TsiPoint tsi(List<MarketCandle> bars, int endInclusive) {
        double[] changes = new double[endInclusive];
        double[] magnitudes = new double[endInclusive];
        for (int i = 1; i <= endInclusive; i++) {
            changes[i - 1] = bars.get(i).close().subtract(bars.get(i - 1).close()).doubleValue();
            magnitudes[i - 1] = Math.abs(changes[i - 1]);
        }
        double[] numerator = emaSeries(emaSeries(changes, LONG_PERIOD), SHORT_PERIOD);
        double[] denominator = emaSeries(emaSeries(magnitudes, LONG_PERIOD), SHORT_PERIOD);
        double[] values = new double[numerator.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = denominator[i] == 0.0 ? 0.0 : 100.0 * numerator[i] / denominator[i];
        }
        double[] signals = emaSeries(values, SIGNAL_PERIOD);
        if (signals.length == 0) return new TsiPoint(Double.NaN, Double.NaN);
        return new TsiPoint(values[values.length - 1], signals[signals.length - 1]);
    }

    private static double[] emaSeries(double[] input, int period) {
        if (input.length < period) return new double[0];
        double[] output = new double[input.length - period + 1];
        double sum = 0.0;
        for (int i = 0; i < period; i++) sum += input[i];
        double value = sum / period;
        output[0] = value;
        double alpha = 2.0 / (period + 1.0);
        for (int i = period; i < input.length; i++) {
            value += alpha * (input[i] - value);
            output[i - period + 1] = value;
        }
        return output;
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
