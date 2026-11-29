package in.aitradingsystem.marketdata;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure, deterministic daily-bar coverage analysis for one instrument. It reads only the supplied
 * candles and the exchange calendar; it never touches the database, promotes archive data, or calls
 * a broker. Output feeds data-readiness reporting ahead of any promotion into canonical storage.
 */
public final class DailyCoverageAnalyzer {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int SESSION_LOOKBACK_DAYS = 14;

    private DailyCoverageAnalyzer() {}

    /**
     * @param candles chronological daily candles for a single instrument (may be empty)
     * @param calendar exchange session calendar
     * @param asOf evaluation instant used for staleness
     */
    public static DailyCoverageReport analyze(long instrumentId, String tradingSymbol, String exchange,
            List<MarketCandle> candles, MarketSessionCalendar calendar, Instant asOf) {
        if (calendar == null || asOf == null) throw new IllegalArgumentException("calendar and asOf are required");
        List<String> notes = new ArrayList<>();
        if (candles == null || candles.isEmpty()) {
            notes.add("NO_CANDLES");
            return new DailyCoverageReport(instrumentId, tradingSymbol, exchange, "ONE_DAY",
                    null, null, 0, 0, 0, 0, true, 0, 0, false, true, notes);
        }

        LocalDate firstDate = dateOf(candles.get(0));
        LocalDate lastDate = dateOf(candles.get(candles.size() - 1));
        int barCount = candles.size();

        Set<Instant> seen = new HashSet<>();
        int duplicates = 0;
        boolean chronological = true;
        int invalidOhlc = 0;
        int zeroVolume = 0;
        int barsOnTradingDays = 0;
        boolean barsOnNonTradingDays = false;
        Instant previous = null;
        for (MarketCandle c : candles) {
            if (!seen.add(c.candleTime())) duplicates++;
            if (previous != null && !c.candleTime().isAfter(previous)) chronological = false;
            previous = c.candleTime();
            if (invalidOhlc(c)) invalidOhlc++;
            if (c.volume() == 0L) zeroVolume++;
            LocalDate d = dateOf(c);
            if (calendar.isTradingDay(d)) barsOnTradingDays++;
            else barsOnNonTradingDays = true;
        }

        int expectedSessions = 0;
        for (LocalDate d = firstDate; !d.isAfter(lastDate); d = d.plusDays(1)) {
            if (calendar.isTradingDay(d)) expectedSessions++;
        }
        int missing = Math.max(0, expectedSessions - barsOnTradingDays);

        boolean stale = isStale(calendar, candles.get(candles.size() - 1).candleTime(), asOf);

        if (duplicates > 0) notes.add("DUPLICATE_TIMESTAMPS");
        if (!chronological) notes.add("OUT_OF_ORDER");
        if (invalidOhlc > 0) notes.add("INVALID_OHLC_BARS");
        if (missing > 0) notes.add("MISSING_SESSIONS");
        if (barsOnNonTradingDays) notes.add("BARS_ON_NON_TRADING_DAYS");
        if (stale) notes.add("STALE_VS_CALENDAR");
        if (zeroVolume > 0) notes.add("ZERO_VOLUME_BARS");

        return new DailyCoverageReport(instrumentId, tradingSymbol, exchange, "ONE_DAY",
                firstDate, lastDate, barCount, expectedSessions, missing, duplicates, chronological,
                invalidOhlc, zeroVolume, barsOnNonTradingDays, stale, notes);
    }

    private static boolean invalidOhlc(MarketCandle c) {
        if (c.open().signum() <= 0 || c.high().signum() <= 0 || c.low().signum() <= 0 || c.close().signum() <= 0) return true;
        if (c.high().compareTo(c.low()) < 0) return true;
        if (c.open().compareTo(c.high()) > 0 || c.open().compareTo(c.low()) < 0) return true;
        return c.close().compareTo(c.high()) > 0 || c.close().compareTo(c.low()) < 0;
    }

    private static LocalDate dateOf(MarketCandle c) {
        return c.candleTime().atZone(IST).toLocalDate();
    }

    private static boolean isStale(MarketSessionCalendar calendar, Instant latestBar, Instant asOf) {
        LocalDate day = asOf.atZone(IST).toLocalDate();
        for (int offset = 0; offset <= SESSION_LOOKBACK_DAYS; offset++) {
            LocalDate candidate = day.minusDays(offset);
            if (!calendar.isTradingDay(candidate)) continue;
            MarketSession session = calendar.session(candidate);
            if (asOf.isBefore(session.close().toInstant())) continue;
            List<ExpectedCandleSlot> slots = calendar.expectedSlots(candidate, HistoricalCandleInterval.ONE_DAY);
            if (!slots.isEmpty()) return latestBar.isBefore(slots.get(0).timestamp());
        }
        return false; // no completed session resolvable: do not assert staleness
    }
}
