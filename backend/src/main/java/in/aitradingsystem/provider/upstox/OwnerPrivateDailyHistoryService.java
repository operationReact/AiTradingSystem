package in.aitradingsystem.provider.upstox;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Bounded owner-only Upstox daily history ingestion. Rows are stored in the
 * owner-private archive and are never copied to shared market-data tables.
 */
@Service
public final class OwnerPrivateDailyHistoryService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    // Upstox V3 daily history allows up to one decade per request.
    private static final long MAX_CALENDAR_DAYS = 3650;

    public record Result(long instrumentId, String tradingSymbol, String source,
            LocalDate fromDate, LocalDate throughDate, int expectedSessions,
            int receivedSessions, long storedCandles, boolean complete, String status) {}

    private final InstrumentMasterService instruments;
    private final UpstoxAnalyticsSource source;
    private final UpstoxNseEquityIsinSource isinSource;
    private final OwnerPrivateDailyHistoryRepository archive;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final String ownerSubject;
    private final boolean ownerPrivateHistoryEnabled;

    public OwnerPrivateDailyHistoryService(InstrumentMasterService instruments,
            UpstoxAnalyticsSource source, UpstoxNseEquityIsinSource isinSource,
            OwnerPrivateDailyHistoryRepository archive, MarketSessionCalendar calendar,
            Clock clock, @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            @Value("${MINTTICK_UPSTOX_OWNER_PRIVATE_HISTORY_ENABLED:false}") boolean ownerPrivateHistoryEnabled) {
        this.instruments = instruments;
        this.source = source;
        this.isinSource = isinSource;
        this.archive = archive;
        this.calendar = calendar;
        this.clock = clock;
        this.ownerSubject = ownerSubject == null ? "" : ownerSubject.trim();
        this.ownerPrivateHistoryEnabled = ownerPrivateHistoryEnabled;
    }

    public boolean authorizes(String subject) {
        return !ownerSubject.isBlank() && ownerSubject.equals(subject);
    }

    public Result acquire(String subject, long instrumentId, LocalDate from, LocalDate through) {
        if (!authorizes(subject)) throw new DailyHistoryException("OWNER_NOT_AUTHORIZED");
        if (!ownerPrivateHistoryEnabled) throw new DailyHistoryException("OWNER_PRIVATE_HISTORY_DISABLED");
        if (!source.enabled()) throw new DailyHistoryException("UPSTOX_ANALYTICS_DISABLED");
        LocalDate today = clock.instant().atZone(IST).toLocalDate();
        if (instrumentId < 1 || from == null || through == null || from.isAfter(through)
                || through.isAfter(today) || ChronoUnit.DAYS.between(from, through) > MAX_CALENDAR_DAYS) {
            throw new DailyHistoryException("INVALID_HISTORY_WINDOW");
        }
        Instrument instrument;
        try {
            instrument = instruments.requireActiveInstrument(instrumentId);
        } catch (RuntimeException unavailable) {
            throw new DailyHistoryException("INSTRUMENT_UNAVAILABLE");
        }
        if (!"NSE".equals(instrument.exchange()) || instrument.tradingSymbol() == null
                || !instrument.tradingSymbol().matches("[A-Z0-9&._/+-]{1,100}-EQ")
                || instrument.symbolToken() == null || instrument.catalogueVersion() == null) {
            throw new DailyHistoryException("NSE_EQ_INSTRUMENT_REQUIRED");
        }
        String isin = isinSource.resolve("NSE", instrument.tradingSymbol())
                .orElseThrow(() -> new DailyHistoryException("UPSTOX_ISIN_MAPPING_UNAVAILABLE"));
        Instant attemptedAt = clock.instant();
        if (!archive.claim(ownerSubject, isin, from, through, attemptedAt)) {
            throw new DailyHistoryException("HISTORY_WINDOW_ALREADY_RUNNING");
        }
        try {
            UpstoxAnalyticsSource.HistoricalCandleBatch candleBatch =
                    source.historicalEquityCandleBatch("NSE_EQ|" + isin, "days", 1, from, through);
            List<UpstoxAnalyticsSource.Candle> received = candleBatch.candles();
            Set<LocalDate> expected = new HashSet<>(calendar.expectedSessionDates(from, through,
                    in.aitradingsystem.marketdata.HistoricalCandleInterval.ONE_DAY));
            Map<LocalDate, UpstoxAnalyticsSource.Candle> candlesBySession = new HashMap<>();
            Set<LocalDate> conflictingSessions = new HashSet<>();
            Set<LocalDate> outOfCalendarSessions = new HashSet<>();
            Instant fetchedAt = clock.instant();
            for (UpstoxAnalyticsSource.Candle candle : received) {
                LocalDate session = candle.time().atZone(IST).toLocalDate();
                if (!expected.contains(session)) {
                    // Keep verified in-calendar dates while excluding this row. The
                    // source/calendar discrepancy remains visible as INCOMPLETE.
                    outOfCalendarSessions.add(session);
                    continue;
                }
                if (conflictingSessions.contains(session)) continue;
                UpstoxAnalyticsSource.Candle previous = candlesBySession.putIfAbsent(session, candle);
                if (previous != null) {
                    if (sameDailyValues(previous, candle)) continue;
                    // Preserve the rest of a valid response while excluding the
                    // ambiguous day. The window remains incomplete and carries
                    // an explicit quality code for later review/retry.
                    candlesBySession.remove(session);
                    conflictingSessions.add(session);
                }
            }
            List<OwnerPrivateDailyHistoryRepository.DailyBar> bars = new ArrayList<>(candlesBySession.size());
            for (Map.Entry<LocalDate, UpstoxAnalyticsSource.Candle> entry : candlesBySession.entrySet()) {
                LocalDate session = entry.getKey();
                UpstoxAnalyticsSource.Candle candle = entry.getValue();
                Instant canonicalTime = calendar.expectedSlots(session,
                        in.aitradingsystem.marketdata.HistoricalCandleInterval.ONE_DAY)
                        .getFirst().timestamp();
                bars.add(new OwnerPrivateDailyHistoryRepository.DailyBar(session, canonicalTime,
                        candle.open(), candle.high(), candle.low(), candle.close(), candle.volume()));
            }
            boolean complete = candleBatch.rejectedRows() == 0
                    && conflictingSessions.isEmpty() && outOfCalendarSessions.isEmpty()
                    && !expected.isEmpty() && candlesBySession.keySet().containsAll(expected)
                    && bars.stream().allMatch(bar -> bar.volume() > 0);
            String qualityErrorCode = candleBatch.rejectedRows() > 0
                    ? "UPSTOX_INVALID_CANDLES"
                    : !outOfCalendarSessions.isEmpty() ? "UPSTOX_DAILY_SESSION_MISMATCH"
                    : !conflictingSessions.isEmpty() ? "UPSTOX_DUPLICATE_SESSION_CONFLICT" : null;
            archive.finish(ownerSubject, instrument, isin, from, through, attemptedAt,
                    fetchedAt, bars, expected.size(), complete, qualityErrorCode);
            return new Result(instrument.id(), instrument.tradingSymbol(), "UPSTOX_OWNER_PRIVATE",
                    from, through, expected.size(), bars.size(),
                    archive.count(ownerSubject, isin, from, through), complete,
                    complete ? "SUCCEEDED" : "INCOMPLETE");
        } catch (DailyHistoryException failure) {
            archive.fail(ownerSubject, isin, from, through, attemptedAt, failure.code());
            throw failure;
        } catch (RuntimeException failure) {
            String code = safeCode(failure);
            archive.fail(ownerSubject, isin, from, through, attemptedAt, code);
            throw new DailyHistoryException(code);
        }
    }

    private static boolean sameDailyValues(UpstoxAnalyticsSource.Candle left,
            UpstoxAnalyticsSource.Candle right) {
        return left.open().compareTo(right.open()) == 0
                && left.high().compareTo(right.high()) == 0
                && left.low().compareTo(right.low()) == 0
                && left.close().compareTo(right.close()) == 0
                && left.volume() == right.volume();
    }

    /** One durable backfill step for the server-side, owner-only full-universe collector. */
    public Optional<Result> acquireNext(String subject, long instrumentId, LocalDate historyFloor) {
        if (!authorizes(subject)) throw new DailyHistoryException("OWNER_NOT_AUTHORIZED");
        if (!ownerPrivateHistoryEnabled) throw new DailyHistoryException("OWNER_PRIVATE_HISTORY_DISABLED");
        LocalDate through = clock.instant().atZone(IST).toLocalDate().minusDays(1);
        for (int i = 0; i < 14 && !calendar.isTradingDay(through); i++) through = through.minusDays(1);
        if (historyFloor == null || historyFloor.isAfter(through) || !calendar.isTradingDay(through)) {
            return Optional.empty();
        }
        Instrument instrument;
        try {
            instrument = instruments.requireActiveInstrument(instrumentId);
        } catch (RuntimeException unavailable) {
            throw new DailyHistoryException("INSTRUMENT_UNAVAILABLE");
        }
        if (!"NSE".equals(instrument.exchange()) || instrument.tradingSymbol() == null
                || !instrument.tradingSymbol().matches("[A-Z0-9&._/+-]{1,100}-EQ")) {
            throw new DailyHistoryException("NSE_EQ_INSTRUMENT_REQUIRED");
        }
        String isin = isinSource.resolve("NSE", instrument.tradingSymbol())
                .orElseThrow(() -> new DailyHistoryException("UPSTOX_ISIN_MAPPING_UNAVAILABLE"));
        Optional<OwnerPrivateDailyHistoryRepository.Window> next = archive.nextWindow(
                ownerSubject, isin, historyFloor, through, clock.instant());
        if (next.isEmpty()) return Optional.empty();
        var window = next.get();
        return Optional.of(acquire(subject, instrumentId, window.from(), window.through()));
    }

    private static String safeCode(RuntimeException failure) {
        if (failure instanceof IllegalStateException state && state.getMessage() != null
                && state.getMessage().matches("UPSTOX_[A-Z0-9_]{1,72}")) return state.getMessage();
        return "UPSTOX_READ_UNAVAILABLE";
    }

    public static final class DailyHistoryException extends RuntimeException {
        private final String code;
        public DailyHistoryException(String code) { super(code); this.code = code; }
        public String code() { return code; }
    }
}
