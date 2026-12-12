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
 * STR-016 intraday research prototype: bullish MACD(12,26,9) signal-line
 * crossover below zero, with rising close and MACD confirmation. Distinct from STR-005's above-zero rule. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayMacdSignalResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_MACD_SIGNAL_RESEARCH_V1";
    private static final int FAST = 12;
    private static final int SLOW = 26;
    private static final int SIGNAL = 9;
    private static final int WARMUP = 60;
    private static final int STOP_LOOKBACK = 5;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday MACD Signal Crossover (research)",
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
        double previousLine = SwingIndicators.macdLine(bars, last - 1, FAST, SLOW);
        double previousSignal = SwingIndicators.macdSignal(bars, last - 1, FAST, SLOW, SIGNAL);
        double line = SwingIndicators.macdLine(bars, last, FAST, SLOW);
        double signal = SwingIndicators.macdSignal(bars, last, FAST, SLOW, SIGNAL);
        if (!Double.isFinite(previousLine) || !Double.isFinite(previousSignal)
                || !Double.isFinite(line) || !Double.isFinite(signal)
                || !(previousLine <= previousSignal && line > signal && line < 0.0 && line > previousLine)) return Optional.empty();
        if (latest.close().compareTo(bars.get(last - 1).close()) <= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.57 + Math.min(0.28, (line - signal) / Math.max(0.01, latest.close().doubleValue()) * 50.0), latest.close(), stop, target, latest.candleTime(),
                List.of("MACD_CROSSED_ABOVE_SIGNAL_BELOW_ZERO", "RISING_MACD_AND_CLOSE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
