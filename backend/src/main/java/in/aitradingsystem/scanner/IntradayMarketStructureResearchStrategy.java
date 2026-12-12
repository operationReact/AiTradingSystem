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
 * STR-012 intraday research prototype: fresh close breakout after confirmed
 * higher highs and higher lows using a strict two-bar pivot on either side. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayMarketStructureResearchStrategy implements ScannerStrategy {
    public static final String NAME = "INTRADAY_HIGHER_HIGH_LOW_RESEARCH_V1";
    private static final int PIVOT_WIDTH = 2;
    private static final int WARMUP = 21;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    @Override public String name() { return NAME; }
    @Override public int minimumCandles() { return WARMUP; }

    @Override public StrategyDescriptor descriptor() {
        return new StrategyDescriptor(NAME, "1", "Intraday Higher High Higher Low (research)",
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
        // The signal candle cannot establish or confirm the structure it breaks.
        var highs = new java.util.ArrayList<Integer>();
        var lows = new java.util.ArrayList<Integer>();
        for (int i = PIVOT_WIDTH; i + PIVOT_WIDTH < last; i++) {
            boolean high = isPivot(bars, i, true);
            boolean low = isPivot(bars, i, false);
            if (high && low) continue; // ambiguous outside candle
            if (high) highs.add(i);
            if (low) lows.add(i);
        }
        if (highs.size() < 2 || lows.size() < 2) return Optional.empty();
        int h1 = highs.get(highs.size() - 2), h2 = highs.getLast();
        int l1 = lows.get(lows.size() - 2), l2 = lows.getLast();
        if (!(h1 < l1 && l1 < h2 && h2 < l2)) return Optional.empty();
        BigDecimal breakout = bars.get(h2).high();
        if (breakout.compareTo(bars.get(h1).high()) <= 0
                || bars.get(l2).low().compareTo(bars.get(l1).low()) <= 0
                || bars.get(last - 1).close().compareTo(breakout) > 0
                || latest.close().compareTo(breakout) <= 0) return Optional.empty();
        BigDecimal stop = bars.get(l2).low().setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("CONFIRMED_HIGHER_HIGHS", "CONFIRMED_HIGHER_LOWS", "FRESH_CLOSE_ABOVE_SWING_HIGH", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean isPivot(List<MarketCandle> bars, int i, boolean high) {
        BigDecimal value = high ? bars.get(i).high() : bars.get(i).low();
        for (int j = i - PIVOT_WIDTH; j <= i + PIVOT_WIDTH; j++) {
            if (j == i) continue;
            BigDecimal neighbor = high ? bars.get(j).high() : bars.get(j).low();
            if (high ? value.compareTo(neighbor) <= 0 : value.compareTo(neighbor) >= 0) return false;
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
