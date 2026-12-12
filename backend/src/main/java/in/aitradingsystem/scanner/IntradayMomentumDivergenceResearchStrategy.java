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
 * STR-019 intraday research prototype: bullish price/RSI divergence between
 * two confirmed swing lows, followed by a fresh close above the confirmation range. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayMomentumDivergenceResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_MOMENTUM_DIVERGENCE_RESEARCH_V1";
    private static final int PIVOT_WIDTH = 2;
    private static final int WARMUP = 24;
    private static final int RSI_PERIOD = 14;
    private static final double MIN_RSI_IMPROVEMENT = 3.0;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Momentum Divergence (research)",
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
        // Confirm both lows strictly before the signal candle, using only completed bars.
        var lows = new java.util.ArrayList<Integer>();
        for (int i = RSI_PERIOD; i + PIVOT_WIDTH < last; i++) {
            if (isPivotLow(bars, i)) lows.add(i);
        }
        if (lows.size() < 2) return Optional.empty();
        int l1 = lows.get(lows.size() - 2), l2 = lows.getLast();
        if (l2 - l1 < 5 || l2 - l1 > 30 || last - l2 > 8) return Optional.empty();
        BigDecimal secondLow = bars.get(l2).low();
        if (secondLow.compareTo(bars.get(l1).low()) >= 0) return Optional.empty();
        double firstRsi = SwingIndicators.rsi(bars, l1, RSI_PERIOD);
        double secondRsi = SwingIndicators.rsi(bars, l2, RSI_PERIOD);
        if (!Double.isFinite(firstRsi) || !Double.isFinite(secondRsi)
                || secondRsi - firstRsi < MIN_RSI_IMPROVEMENT) return Optional.empty();
        BigDecimal confirmationHigh = IndicatorMath.highestHigh(bars, l2 + 1, l2 + PIVOT_WIDTH + 1);
        // A subsequent undercut invalidates the structure, even on the signal bar.
        for (int i = l2 + 1; i <= last; i++) {
            if (bars.get(i).low().compareTo(secondLow) <= 0) return Optional.empty();
        }
        if (bars.get(last - 1).close().compareTo(confirmationHigh) > 0
                || latest.close().compareTo(confirmationHigh) <= 0) return Optional.empty();
        BigDecimal stop = secondLow.setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("CONFIRMED_PRICE_LOWER_LOW", "RSI14_HIGHER_LOW_AT_LEAST_3_POINTS", "FRESH_CLOSE_ABOVE_PIVOT_CONFIRMATION_RANGE", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean isPivotLow(List<MarketCandle> bars, int i) {
        BigDecimal low = bars.get(i).low();
        for (int j = i - PIVOT_WIDTH; j <= i + PIVOT_WIDTH; j++) {
            if (j != i && low.compareTo(bars.get(j).low()) >= 0) return false;
        }
        return true;
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
