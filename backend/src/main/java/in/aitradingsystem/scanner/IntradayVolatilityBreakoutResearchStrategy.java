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
 * STR-027 intraday research prototype: fresh bullish price impulse exceeding
 * 1.5 times prior Wilder ATR, using completed session-local candles. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayVolatilityBreakoutResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_VOLATILITY_BREAKOUT_RESEARCH_V1";
    private static final int ATR_PERIOD = 14;
    private static final double ATR_MULTIPLE = 1.5;
    private static final int WARMUP = 20;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Volatility Breakout (research)",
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
        double priorAtr = SwingIndicators.atr(bars, last - 1, ATR_PERIOD);
        double earlierAtr = SwingIndicators.atr(bars, last - 2, ATR_PERIOD);
        if (!Double.isFinite(priorAtr) || !Double.isFinite(earlierAtr) || priorAtr <= 0 || earlierAtr <= 0)
            return Optional.empty();
        BigDecimal previousClose = bars.get(last - 1).close();
        BigDecimal impulse = latest.close().subtract(previousClose);
        BigDecimal previousImpulse = previousClose.subtract(bars.get(last - 2).close());
        BigDecimal threshold = BigDecimal.valueOf(priorAtr).multiply(BigDecimal.valueOf(ATR_MULTIPLE));
        BigDecimal previousThreshold = BigDecimal.valueOf(earlierAtr).multiply(BigDecimal.valueOf(ATR_MULTIPLE));
        if (impulse.compareTo(threshold) <= 0 || previousImpulse.compareTo(previousThreshold) > 0
                || latest.close().compareTo(latest.open()) <= 0
                || latest.high().subtract(latest.low()).compareTo(threshold) < 0) return Optional.empty();
        BigDecimal stop = previousClose.subtract(BigDecimal.valueOf(priorAtr)).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_CLOSE_IMPULSE_ABOVE_1_5_PRIOR_ATR", "BULLISH_RANGE_EXPANSION", "PRIOR_ATR14_STOP", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
