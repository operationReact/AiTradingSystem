package in.aitradingsystem.marketdata;

import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** NSE cash baseline; exchange holidays are supplied by the market_holiday table. */
@Service
public class IndianCashMarketCalendar implements MarketSessionCalendar {
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalTime OPEN = LocalTime.of(9, 15);
    private static final LocalTime CLOSE = LocalTime.of(15, 30);
    // NSE/CMTR/76941: special Diwali Muhurat cash trading on Sunday 2026-11-08.
    // Without per-security CAS classification, terminate the common continuous
    // session at 15:15 IST (the earliest cash close), not 15:30 for non-CAS.
    // Never treat the exception as a general weekend-trading permission.
    private static final LocalDate MUHURAT_2026 = LocalDate.of(2026, 11, 8);
    private static final LocalTime MUHURAT_OPEN = LocalTime.of(14, 20);
    private static final LocalTime MUHURAT_CONSERVATIVE_CLOSE = LocalTime.of(15, 15);
    private final JdbcTemplate jdbc;

    public IndianCashMarketCalendar(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean isTradingDay(LocalDate date) {
        if (date == null) throw new IllegalArgumentException("date is required");
        if (MUHURAT_2026.equals(date)) return true;
        if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) return false;
        return jdbc.queryForObject("SELECT NOT EXISTS (SELECT 1 FROM market_holiday WHERE trade_date = ? AND market = 'NSE_CASH')",
                Boolean.class, date);
    }

    @Override
    public MarketSession session(LocalDate date) {
        boolean trading = isTradingDay(date);
        if (MUHURAT_2026.equals(date)) {
            return new MarketSession(date, ZonedDateTime.of(date, MUHURAT_OPEN, ZONE),
                    ZonedDateTime.of(date, MUHURAT_CONSERVATIVE_CLOSE, ZONE), trading);
        }
        return new MarketSession(date, ZonedDateTime.of(date, OPEN, ZONE),
                ZonedDateTime.of(date, CLOSE, ZONE), trading);
    }

    @Override
    public boolean isInsideCashSession(Instant instant) {
        if (instant == null) return false;
        ZonedDateTime local = instant.atZone(ZONE);
        MarketSession s = session(local.toLocalDate());
        return s.tradingDay() && !instant.isBefore(s.open().toInstant()) && instant.isBefore(s.close().toInstant());
    }

    /**
     * Conservative cash-equity entry cutoff; reserve the final 15 minutes of
     * the actual exchange session for position reduction. This is NOT an
     * assertion that any broker will automatically close a position.
     */
    public boolean intradayEntryCutoffReached(Instant instant) {
        if (instant == null) return true;
        var s = session(instant.atZone(ZONE).toLocalDate());
        return s.tradingDay()
            && !instant.isBefore(s.close().minusMinutes(15).toInstant());
    }

    @Override
    public List<ExpectedCandleSlot> expectedSlots(LocalDate date, HistoricalCandleInterval interval) {
        if (interval == null) throw new IllegalArgumentException("interval is required");
        MarketSession s = session(date);
        if (!s.tradingDay()) return List.of();
        Duration step = duration(interval);
        if (interval == HistoricalCandleInterval.ONE_DAY) {
            return List.of(new ExpectedCandleSlot(s.open().toInstant(), interval));
        }
        List<ExpectedCandleSlot> slots = new ArrayList<>();
        for (Instant t = s.open().toInstant(); t.isBefore(s.close().toInstant()); t = t.plus(step)) {
            slots.add(new ExpectedCandleSlot(t, interval));
        }
        return List.copyOf(slots);
    }

    @Override
    public List<LocalDate> expectedSessionDates(LocalDate from, LocalDate through,
            HistoricalCandleInterval interval) {
        if (from == null || through == null || from.isAfter(through) || interval == null) {
            throw new IllegalArgumentException("valid session date range and interval are required");
        }
        if (interval == HistoricalCandleInterval.ONE_DAY) {
            var holidays = new java.util.HashSet<>(jdbc.query(
                    "SELECT trade_date FROM market_holiday WHERE market='NSE_CASH' AND trade_date BETWEEN ? AND ?",
                    (rs, row) -> rs.getObject(1, LocalDate.class), from, through));
            List<LocalDate> dates = new ArrayList<>();
            for (LocalDate date = from; !date.isAfter(through); date = date.plusDays(1)) {
                boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY
                        || date.getDayOfWeek() == DayOfWeek.SUNDAY;
                boolean specialWeekendSession = MUHURAT_2026.equals(date);
                if (specialWeekendSession || (!weekend && !holidays.contains(date))) dates.add(date);
            }
            return List.copyOf(dates);
        }
        return MarketSessionCalendar.super.expectedSessionDates(from, through, interval);
    }

    @Override
    public Optional<Instant> previousExpectedCandle(Instant candle, HistoricalCandleInterval interval) {
        if (candle == null || interval == null) return Optional.empty();
        LocalDate date = candle.atZone(ZONE).toLocalDate();
        // Bounded lookback avoids an infinite scan when a holiday calendar is misconfigured.
        for (int offset = 0; offset <= 14; offset++) {
            LocalDate candidate = date.minusDays(offset);
            List<ExpectedCandleSlot> slots = expectedSlots(candidate, interval);
            for (int i = slots.size() - 1; i >= 0; i--) {
                Instant timestamp = slots.get(i).timestamp();
                if (timestamp.isBefore(candle)) return Optional.of(timestamp);
            }
        }
        return Optional.empty();
    }

    private static Duration duration(HistoricalCandleInterval interval) {
        return switch (interval) {
            case ONE_MINUTE -> Duration.ofMinutes(1);
            case THREE_MINUTE -> Duration.ofMinutes(3);
            case FIVE_MINUTE -> Duration.ofMinutes(5);
            case TEN_MINUTE -> Duration.ofMinutes(10);
            case FIFTEEN_MINUTE -> Duration.ofMinutes(15);
            case THIRTY_MINUTE -> Duration.ofMinutes(30);
            case ONE_HOUR -> Duration.ofHours(1);
            case ONE_DAY -> Duration.ofDays(1);
        };
    }
}
