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
 * STR-018 intraday research prototype: fresh stochastic %K(14)/%D(3) bullish cross
 * in the 50–80 momentum zone, with a 20-bar SMA trend filter. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayStochasticMomentumResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_STOCHASTIC_MOMENTUM_RESEARCH_V1";
    private static final int K_PERIOD = 14;
    private static final int D_SMOOTH = 3;
    private static final int TREND_PERIOD = 20;
    private static final int STOP_LOOKBACK = 5;
    private static final int WARMUP = 22;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Stochastic Momentum (research)",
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
        double previousK = SwingRuleIndicators.stochK(bars, last - 1, K_PERIOD);
        double previousD = SwingRuleIndicators.stochD(bars, last - 1, K_PERIOD, D_SMOOTH);
        double currentK = SwingRuleIndicators.stochK(bars, last, K_PERIOD);
        double currentD = SwingRuleIndicators.stochD(bars, last, K_PERIOD, D_SMOOTH);
        double trendSma = SwingIndicators.sma(bars, last, TREND_PERIOD);
        if (!Double.isFinite(previousK) || !Double.isFinite(previousD)
                || !Double.isFinite(currentK) || !Double.isFinite(currentD)
                || !Double.isFinite(trendSma)
                || !(previousK <= previousD && currentK > currentD && currentK >= 50.0 && currentK <= 80.0)
                || latest.close().doubleValue() <= trendSma
                || latest.close().compareTo(bars.get(last - 1).close()) <= 0) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_STOCH_K_CROSS_ABOVE_D", "STOCH_K_BETWEEN_50_AND_80", "CLOSE_ABOVE_20_BAR_SMA", "RISING_CLOSE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
