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

/** STR-043 intraday research prototype: early bullish reversal after a weak prior session and a gap-down open. Prior daily data requires trusted calendar and source alignment. No automatic registration or execution authority. */
public final class IntradayOvernightReversalResearch {
    public static final String NAME = "INTRADAY_OVERNIGHT_REVERSAL_RESEARCH_V1";
    private static final int WARMUP = 4;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    /** Calendar dates must be supplied by trusted upstream orchestration; this validates alignment, not custody. */
    public Optional<ScanCandidate> evaluate(ScanContext context, LocalDate expectedPriorSession,
                                            MarketCandle priorDaily) {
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
        if (expectedPriorSession == null || priorDaily == null || !expectedPriorSession.isBefore(date)
                || expectedPriorSession.isBefore(date.minusDays(7))
                || priorDaily.candleTime() == null
                || !priorDaily.candleTime().atZone(INDIA).toLocalDate().equals(expectedPriorSession)
                || priorDaily.instrumentId() != context.instrumentId()
                || !context.tradingSymbol().equals(priorDaily.tradingSymbol())
                || !context.exchange().equals(priorDaily.exchange())
                || !"ONE_DAY".equals(priorDaily.interval()) || priorDaily.volume() <= 0
                || !validPrices(priorDaily) || priorDaily.high().compareTo(priorDaily.low()) <= 0)
            return Optional.empty();

        BigDecimal priorRange = priorDaily.high().subtract(priorDaily.low());
        BigDecimal priorClose = priorDaily.close();
        BigDecimal gap = priorClose.subtract(bars.getFirst().open());
        if (bars.size() > 12
                || priorDaily.open().subtract(priorClose).compareTo(priorDaily.open().multiply(new BigDecimal("0.02"))) < 0
                || priorClose.subtract(priorDaily.low()).compareTo(priorRange.multiply(new BigDecimal("0.25"))) > 0
                || gap.compareTo(priorClose.multiply(new BigDecimal("0.005"))) < 0
                || gap.compareTo(priorClose.multiply(new BigDecimal("0.03"))) > 0) return Optional.empty();
        BigDecimal resistance = priorDaily.low().max(bars.getFirst().high());
        for (int i = 1; i < last; i++) {
            if (bars.get(i).close().compareTo(resistance) > 0) return Optional.empty();
        }
        if (latest.close().compareTo(resistance) <= 0 || latest.close().compareTo(latest.open()) <= 0)
            return Optional.empty();
        BigDecimal stop = IndicatorMath.lowestLow(bars, 0, last + 1).setScale(2, RoundingMode.DOWN);
        BigDecimal target = priorDaily.high().add(priorDaily.low()).divide(BigDecimal.TWO, 2, RoundingMode.DOWN);
        BigDecimal risk = latest.close().subtract(stop);
        if (stop.signum() <= 0 || risk.signum() <= 0 || target.subtract(latest.close()).compareTo(risk) < 0) return Optional.empty();
        return Optional.of(new ScanCandidate(context.instrumentId(), context.tradingSymbol(), context.exchange(),
                context.interval(), NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                List.of("PRIOR_BEARISH_SESSION_CLOSE_NEAR_LOW", "GAP_DOWN_0_5_TO_3_PERCENT", "EARLY_FIRST_RECLAIM_OF_PRIOR_LOW_AND_OPENING_HIGH", "PRIOR_DAILY_MIDPOINT_TARGET_AT_LEAST_1R", "COMPLETE_SESSION_PREFIX", "RESEARCH_CANDIDATE_ONLY")));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open() != null && b.high() != null && b.low() != null && b.close() != null
                && b.low().signum() > 0 && b.high().compareTo(b.low()) >= 0
                && b.open().compareTo(b.low()) >= 0 && b.open().compareTo(b.high()) <= 0
                && b.close().compareTo(b.low()) >= 0 && b.close().compareTo(b.high()) <= 0
                && Double.isFinite(b.high().doubleValue());
    }
}
