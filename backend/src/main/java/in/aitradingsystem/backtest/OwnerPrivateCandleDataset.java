package in.aitradingsystem.backtest;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads the owner's broker-history dataset for historical evaluation.
 *
 * <p>Access is fail-closed and owner-scoped:
 * <ul>
 *   <li>Requires a bound owner subject ({@code MINTTICK_ANGEL_ONE_OWNER_SUB}); blank rejects.</li>
 *   <li>Reads only rows whose {@code owner_subject} equals the bound owner. Rows of any other
 *       subject are never selected, so they cannot influence a result.</li>
 *   <li>Rows are read in place. They are never copied into the shared {@code market_candle} store,
 *       which the table's own comment forbids.</li>
 * </ul>
 *
 * <p>The window must be complete: every expected NSE session slot must be present, with no unexpected
 * or zero-volume candle. Missing slots are reported explicitly and are never synthesized, and no
 * daily candle is ever substituted for an intraday request.
 */
@Component
public final class OwnerPrivateCandleDataset {
    public static final String DATASET_MARKET = "MARKET_CANDLE";
    public static final String DATASET_OWNER_PRIVATE = "OWNER_PRIVATE_BROKER";
    /** Backtest-level label; individual candles retain their exact broker in source. */
    public static final String SOURCE_OWNER_PRIVATE = "OWNER_PRIVATE_BROKER";
    private static final Set<HistoricalCandleInterval> AVAILABLE_INTERVALS =
        EnumSet.of(HistoricalCandleInterval.FIVE_MINUTE, HistoricalCandleInterval.ONE_HOUR,
            HistoricalCandleInterval.ONE_DAY);
    private static final int MAX_LISTED_INCOMPLETE_SESSIONS = 20;

    /** Explicit coverage for the window. Counts and dates only: no candle values. */
    public record Coverage(
        int sessionsExpected,
        int sessionsComplete,
        int expectedSlots,
        int presentCandles,
        int missingSlots,
        int unexpectedCandles,
        int zeroVolumeCandles,
        List<LocalDate> incompleteSessions,
        Instant firstCandle,
        Instant lastCandle) {}

    public record Loaded(List<MarketCandle> candles, Coverage coverage) {}

    private final JdbcClient jdbc;
    private final MarketSessionCalendar calendar;
    private final String ownerSubject;

    public OwnerPrivateCandleDataset(JdbcClient jdbc, MarketSessionCalendar calendar,
                                     @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.ownerSubject = ownerSubject == null ? "" : ownerSubject.trim();
    }

    /** True when the request names the owner-private dataset. Blank or market means the shared store. */
    public static boolean isOwnerDataset(String dataset) {
        return DATASET_OWNER_PRIVATE.equals(dataset);
    }

    public static boolean isKnownDataset(String dataset) {
        return dataset == null || dataset.isBlank() || DATASET_MARKET.equals(dataset) || DATASET_OWNER_PRIVATE.equals(dataset);
    }

    public boolean bound() {
        return !ownerSubject.isBlank();
    }

    /**
     * Loads the owner's candles for one instrument, interval and inclusive date window.
     *
     * @throws BacktestException DATASET_NOT_AUTHORIZED when no owner is bound;
     *                           DATASET_INTERVAL_NOT_AVAILABLE for intervals the owner dataset does not hold;
     *                           DATA_COVERAGE_INCOMPLETE when any expected slot is missing or any candle is unexpected
     */
    public Loaded load(Instrument instrument, HistoricalCandleInterval interval, LocalDate from, LocalDate to) {
        validateAvailability(interval);
        if (!"NSE".equals(instrument.exchange())) {
            throw new BacktestException("DATASET_NOT_AVAILABLE_FOR_INSTRUMENT",
                "The owner-private dataset is available for NSE instruments only");
        }

        return loadAvailable(instrument, interval, from, to);
    }

    /** Preserve dataset authorization and interval errors before selecting the evaluator. No data is read. */
    void validateAvailability(HistoricalCandleInterval interval) {
        if (!bound()) {
            throw new BacktestException("DATASET_NOT_AUTHORIZED",
                "The owner-private dataset is not available: no owner binding is configured");
        }
        if (!AVAILABLE_INTERVALS.contains(interval)) {
            throw new BacktestException("DATASET_INTERVAL_NOT_AVAILABLE",
                "The owner-private dataset holds FIVE_MINUTE, ONE_HOUR and ONE_DAY candles; " + interval + " is not available");
        }
    }

    private Loaded loadAvailable(Instrument instrument, HistoricalCandleInterval interval, LocalDate from, LocalDate to) {
        Instant fromInclusive = from.atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        Instant toExclusive = to.plusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        List<MarketCandle> candles = interval == HistoricalCandleInterval.ONE_DAY
            ? loadDaily(instrument, interval, from, toExclusive)
            : jdbc.sql("""
                SELECT candle_time, open_price, high_price, low_price, close_price, volume, source, fetched_at
                  FROM owner_private_intraday_candle
                 WHERE owner_subject = :owner
                   AND exchange = :exchange
                   AND symbol_token = :token
                   AND interval = :interval
                   AND candle_time >= :from
                   AND candle_time < :to
                 ORDER BY candle_time
                """)
            .param("owner", ownerSubject)
            .param("exchange", instrument.exchange())
            .param("token", instrument.symbolToken())
            .param("interval", interval.name())
            .param("from", fromInclusive.atOffset(ZoneOffset.UTC))
            .param("to", toExclusive.atOffset(ZoneOffset.UTC))
            .query((rs, row) -> new MarketCandle(
                0L, instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
                instrument.symbolToken(), instrument.catalogueVersion(), interval.name(),
                rs.getTimestamp("candle_time").toInstant(),
                rs.getBigDecimal("open_price"), rs.getBigDecimal("high_price"),
                rs.getBigDecimal("low_price"), rs.getBigDecimal("close_price"),
                rs.getLong("volume"), rs.getString("source"),
                rs.getTimestamp("fetched_at").toInstant()))
            .list();

        Coverage coverage = coverage(candles, interval, from, to);
        if (coverage.missingSlots() > 0 || coverage.unexpectedCandles() > 0 || coverage.zeroVolumeCandles() > 0
                || coverage.sessionsExpected() == 0 || candles.isEmpty()) {
            throw new BacktestException("DATA_COVERAGE_INCOMPLETE",
                "Owner-private " + interval + " coverage is incomplete for " + from + " to " + to
                + ": sessions expected " + coverage.sessionsExpected() + ", complete " + coverage.sessionsComplete()
                + ", missing slots " + coverage.missingSlots()
                + ", unexpected candles " + coverage.unexpectedCandles()
                + ", zero-volume candles " + coverage.zeroVolumeCandles()
                + ". No candles were synthesized or substituted.");
        }
        return new Loaded(candles, coverage);
    }

    private List<MarketCandle> loadDaily(Instrument instrument, HistoricalCandleInterval interval,
            LocalDate from, Instant toExclusive) {
        Instant fromInclusive = from.atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        return jdbc.sql("""
                SELECT candle_time, open_price, high_price, low_price, close_price, volume, source, fetched_at
                  FROM owner_private_daily_candle
                 WHERE owner_subject = :owner AND exchange = :exchange
                   AND instrument_id = :instrumentId AND trading_symbol = :symbol
                   AND symbol_token = :token AND catalogue_version = :catalogueVersion
                   AND interval = :interval
                   AND candle_time >= :from AND candle_time < :to
                 ORDER BY candle_time
                """)
            .param("owner", ownerSubject)
            .param("exchange", instrument.exchange())
            .param("instrumentId", instrument.id())
            .param("symbol", instrument.tradingSymbol())
            .param("token", instrument.symbolToken())
            .param("catalogueVersion", instrument.catalogueVersion())
            .param("interval", interval.name())
            .param("from", fromInclusive.atOffset(ZoneOffset.UTC))
            .param("to", toExclusive.atOffset(ZoneOffset.UTC))
            .query((rs, row) -> new MarketCandle(
                0L, instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
                instrument.symbolToken(), instrument.catalogueVersion(), interval.name(),
                rs.getTimestamp("candle_time").toInstant(),
                rs.getBigDecimal("open_price"), rs.getBigDecimal("high_price"),
                rs.getBigDecimal("low_price"), rs.getBigDecimal("close_price"),
                rs.getLong("volume"), rs.getString("source"),
                rs.getTimestamp("fetched_at").toInstant()))
            .list();
    }

    Coverage coverage(List<MarketCandle> candles, HistoricalCandleInterval interval, LocalDate from, LocalDate to) {
        Set<Instant> expected = new HashSet<>();
        List<LocalDate> sessions = new ArrayList<>();
        java.util.Map<LocalDate, Integer> expectedPerSession = new java.util.HashMap<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            List<ExpectedCandleSlot> slots = calendar.expectedSlots(day, interval);
            if (slots.isEmpty()) continue;
            sessions.add(day);
            expectedPerSession.put(day, slots.size());
            for (ExpectedCandleSlot slot : slots) expected.add(slot.timestamp());
        }

        Set<Instant> present = new HashSet<>();
        int unexpected = 0;
        int zeroVolume = 0;
        java.util.Map<LocalDate, Integer> presentPerSession = new java.util.HashMap<>();
        java.util.Set<LocalDate> invalidSessions = new java.util.HashSet<>();
        for (MarketCandle candle : candles) {
            LocalDate day = candle.candleTime().atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate();
            boolean unique = present.add(candle.candleTime());
            if (!expected.contains(candle.candleTime()) || !unique) {
                unexpected++;
                invalidSessions.add(day);
            } else {
                presentPerSession.merge(day, 1, Integer::sum);
            }
            if (candle.volume() <= 0) {
                zeroVolume++;
                invalidSessions.add(day);
            }
        }

        int missing = 0;
        int complete = 0;
        List<LocalDate> incomplete = new ArrayList<>();
        for (LocalDate day : sessions) {
            int have = presentPerSession.getOrDefault(day, 0);
            int want = expectedPerSession.get(day);
            int absent = want - have;
            missing += absent;
            if (absent > 0 || invalidSessions.contains(day)) {
                if (incomplete.size() < MAX_LISTED_INCOMPLETE_SESSIONS) incomplete.add(day);
            } else {
                complete++;
            }
        }
        return new Coverage(sessions.size(), complete, expected.size(), candles.size(), missing,
            unexpected, zeroVolume, List.copyOf(incomplete),
            candles.isEmpty() ? null : candles.getFirst().candleTime(),
            candles.isEmpty() ? null : candles.getLast().candleTime());
    }
}
