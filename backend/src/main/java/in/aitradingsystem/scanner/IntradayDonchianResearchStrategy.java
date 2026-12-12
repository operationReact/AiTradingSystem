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
 * STR-008 intraday research prototype: 20-bar Donchian breakout with a
 * 50-bar SMA trend filter, using completed session-local candles only. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayDonchianResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_DONCHIAN_RESEARCH_V1";
    private static final int BREAKOUT_LOOKBACK = 20;
    private static final int TREND_SMA = 50;
    private static final int STOP_LOOKBACK = 10;
    private static final int WARMUP = TREND_SMA + 1;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Donchian Trend (research)",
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
        BigDecimal priorHigh = IndicatorMath.highestHigh(bars, last - BREAKOUT_LOOKBACK, last);
        BigDecimal previousHigh = IndicatorMath.highestHigh(bars, last - BREAKOUT_LOOKBACK - 1, last - 1);
        // Neither channel contains its own signal bar; only a fresh close breakout qualifies.
        if (bars.get(last - 1).close().compareTo(previousHigh) > 0
                || latest.close().compareTo(priorHigh) <= 0) return Optional.empty();
        double trendSma = SwingIndicators.sma(bars, last, TREND_SMA);
        if (!Double.isFinite(trendSma) || latest.close().doubleValue() <= trendSma) return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - STOP_LOOKBACK + 1, last + 1)
                .setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.58 + Math.min(0.30, latest.close().subtract(priorHigh)
                        .divide(priorHigh, 8, RoundingMode.HALF_UP).doubleValue() * 20.0), latest.close(), stop, target, latest.candleTime(),
                List.of("FRESH_CLOSE_ABOVE_PRIOR_20_BAR_HIGH", "CLOSE_ABOVE_50_BAR_SMA", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
