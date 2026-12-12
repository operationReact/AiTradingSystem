package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * STR-035 intraday research prototype: first completed intraday close above the high of the prior five trading sessions.
 * Explicit completed daily history and expected exchange session dates are required. No automatic scanner registration
 * or execution authority; source custody and historical certification are separate.
 */
public final class IntradayMultiDayHighBreakoutResearch {
    public static final String NAME = "INTRADAY_MULTI_DAY_HIGH_BREAKOUT_RESEARCH_V1";
    private static final int WARMUP = 11;
    private static final int DAILY_LOOKBACK = 5;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    /** Calendar dates must be supplied by trusted upstream orchestration; this validates alignment, not custody. */
    public Optional<ScanCandidate> evaluate(ScanContext context, List<LocalDate> expectedSessions,
                                            List<MarketCandle> dailyHistory) {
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
        if (expectedSessions == null || dailyHistory == null || expectedSessions.size() != DAILY_LOOKBACK || dailyHistory.size() != expectedSessions.size())
            return Optional.empty();
        LocalDate from = date.minusDays(14);
        LocalDate previousDate = null;
        BigDecimal multiDayHigh = BigDecimal.ZERO;
        for (int i = 0; i < dailyHistory.size(); i++) {
            LocalDate day = expectedSessions.get(i);
            MarketCandle daily = dailyHistory.get(i);
            if (day == null || daily == null || day.isBefore(from) || !day.isBefore(date)
                    || (previousDate != null && (!day.isAfter(previousDate) || day.isAfter(previousDate.plusDays(7))))
                    || daily.candleTime() == null || !daily.candleTime().atZone(INDIA).toLocalDate().equals(day)
                    || daily.instrumentId() != context.instrumentId()
                    || !context.tradingSymbol().equals(daily.tradingSymbol())
                    || !context.exchange().equals(daily.exchange())
                    || !"ONE_DAY".equals(daily.interval()) || daily.volume() <= 0 || !validPrices(daily))
                return Optional.empty();
            multiDayHigh = multiDayHigh.max(daily.high());
            previousDate = day;
        }
        // Exact consecutive exchange-session membership is an upstream calendar contract.
        if (expectedSessions.getLast().isBefore(date.minusDays(7))) return Optional.empty();
        // Only the first session close above the completed daily reference is eligible.
        for (int i = 0; i < last; i++) {
            if (bars.get(i).close().compareTo(multiDayHigh) > 0) return Optional.empty();
        }
        if (latest.close().compareTo(multiDayHigh) <= 0
                || latest.close().compareTo(latest.open()) <= 0
                || BigDecimal.valueOf(latest.volume()).compareTo(IndicatorMath.averageVolume(bars, last - 10, last)) < 0)
            return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, last - 4, last + 1).setScale(2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0) return Optional.empty();
        BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
        if (target.compareTo(latest.close()) <= 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("FIRST_SESSION_CLOSE_ABOVE_PRIOR_5_DAY_HIGH", "PRIOR_FIVE_COMPLETED_DAILY_SESSIONS", "PRIOR_VOLUME_CONFIRMED", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
