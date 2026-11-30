package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * P01-03 / P01-05 historical coverage ledger. Derives, per target instrument, interval and trading
 * session, the expected candle count (exchange calendar), the actual unique present count (archive),
 * the missing count, session completeness and eligibility, failure reasons, retry state and freshness,
 * plus a deterministic eligible-snapshot identifier.
 *
 * <p>Read-only. It never acquires data, never writes, and never confers trading authority. Coverage is
 * derived from the candle rows themselves, not from a cached counter, so it cannot overstate progress.
 * Target instruments that cannot be resolved in the instrument master are reported explicitly as
 * {@code UNRESOLVED} rather than silently skipped.
 */
@Service
public class IntradayCoverageService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final List<String> INTERVALS = List.of("FIVE_MINUTE", "ONE_HOUR");

    private final JdbcTemplate jdbc;
    private final MarketSessionCalendar calendar;
    private final InstrumentMasterService instruments;
    private final List<String> targetSymbols;

    public IntradayCoverageService(JdbcTemplate jdbc, MarketSessionCalendar calendar,
            InstrumentMasterService instruments,
            @Value("${OWNER_PRIVATE_INTRADAY_COVERAGE_SYMBOLS:RELIANCE-EQ,TCS-EQ,INFY-EQ,HDFCBANK-EQ,AXISBANK-EQ}")
                String symbols) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.instruments = instruments;
        // Bound the universe so one coverage request cannot issue an unbounded number of per-instrument
        // queries. The pilot universe is small; a larger configured list is capped, not silently grown.
        this.targetSymbols = Arrays.stream(symbols.split(",", -1)).map(String::trim)
                .filter(s -> !s.isBlank()).distinct().limit(MAX_UNIVERSE).toList();
    }

    static final int MAX_UNIVERSE = 50;

    public record SessionDto(String date, int expected, int present, int missing, int duplicate,
                             boolean complete, boolean eligible, boolean anomalous, int offCalendar, int zeroVolume) {}
    public record IntervalDto(String interval, int requestedSessions, int completeSessions,
                              int eligibleSessions, int anomalousSessions, long expectedTotal,
                              long presentTotal, long missingTotal, double coveragePercent,
                              List<SessionDto> sessions) {}
    public record FailureDto(String interval, String dateFrom, String dateThrough, String status,
                             String errorCode) {}
    public record InstrumentCoverageDto(Long instrumentId, String symbol, String token, String resolution,
                                        List<IntervalDto> intervals, Map<String, String> retryStateByInterval,
                                        String lastCandleTime, List<FailureDto> recentFailures) {}
    public record CoverageReport(String schema, String fromDate, String toDate, String generatedAt,
                                 int targetInstrumentCount, int resolvedInstrumentCount,
                                 List<String> unresolvedSymbols, int fullyCoveredInstruments,
                                 int partiallyCoveredInstruments, int missingInstruments,
                                 int requestedSessions, int completeSessions, int eligibleSessions,
                                 String eligibleSnapshotId, List<InstrumentCoverageDto> instruments) {}

    /** Resolved or unresolved per-instrument inputs, with DB-fetched present counts and metadata. */
    public record InstrumentSource(String symbol, Long instrumentId, String token, boolean resolved,
                                   Map<String, Map<LocalDate, Integer>> presentByInterval,
                                   Map<String, String> retryStateByInterval, String lastCandleTime,
                                   List<FailureDto> recentFailures,
                                   Map<String, Map<LocalDate, IntradayCoverageCalculator.SlotQuality>> qualityByInterval) {
        public InstrumentSource(String symbol, Long instrumentId, String token, boolean resolved,
                                Map<String, Map<LocalDate, Integer>> presentByInterval,
                                Map<String, String> retryStateByInterval, String lastCandleTime,
                                List<FailureDto> recentFailures) {
            this(symbol, instrumentId, token, resolved, presentByInterval, retryStateByInterval,
                    lastCandleTime, recentFailures, Map.of());
        }
    }

    /**
     * Eligible sessions for one owner/token/interval/range, computed by the SAME exact-timestamp
     * qualified ledger the dashboard uses: a session counts only when every expected calendar timestamp
     * is present, with no off-calendar candles and no zero-volume slots. Certification gates and the
     * Control Center therefore share one definition and cannot disagree.
     */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public int eligibleSessions(String ownerSubject, String token, String interval,
            LocalDate from, LocalDate to) {
        if (ownerSubject == null || ownerSubject.isBlank() || token == null
                || !token.matches("[0-9]{1,12}") || !INTERVALS.contains(interval)
                || from == null || to == null || to.isBefore(from)) {
            return 0;
        }
        Instant rangeStart = from.atStartOfDay(IST).toInstant();
        Instant rangeEnd = to.plusDays(1).atStartOfDay(IST).toInstant();
        var expectedSlots = new HashMap<LocalDate, Set<Instant>>();
        var expectedCounts = new HashMap<LocalDate, Integer>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            var times = new HashSet<Instant>();
            for (var slot : calendar.expectedSlots(day, HistoricalCandleInterval.valueOf(interval))) {
                times.add(slot.timestamp());
            }
            if (!times.isEmpty()) {
                expectedSlots.put(day, times);
                expectedCounts.put(day, times.size());
            }
        }
        var quality = qualityByDay(ownerSubject, token, interval, rangeStart, rangeEnd, expectedSlots);
        return IntradayCoverageCalculator.qualifiedCoverage(interval, expectedCounts, quality).eligibleSessions();
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public CoverageReport ownerCoverage(String ownerSubject, LocalDate from, LocalDate to, Instant generatedAt) {
        if (ownerSubject == null || ownerSubject.isBlank()) {
            throw new IllegalArgumentException("Owner subject is required");
        }
        if (from == null || to == null || to.isBefore(from)) {
            throw new IllegalArgumentException("Invalid coverage range");
        }
        Instant rangeStart = from.atStartOfDay(IST).toInstant();
        Instant rangeEnd = to.plusDays(1).atStartOfDay(IST).toInstant();

        // Build the exact calendar once, not once per instrument.
        var expectedSlots = new HashMap<String, Map<LocalDate, Set<Instant>>>();
        var expectedCounts = new HashMap<String, Map<LocalDate, Integer>>();
        for (String interval : INTERVALS) {
            var byDay = new HashMap<LocalDate, Set<Instant>>();
            var counts = new HashMap<LocalDate, Integer>();
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                var times = new HashSet<Instant>();
                for (var slot : calendar.expectedSlots(day, HistoricalCandleInterval.valueOf(interval))) {
                    times.add(slot.timestamp());
                }
                if (!times.isEmpty()) {
                    byDay.put(day, times);
                    counts.put(day, times.size());
                }
            }
            expectedSlots.put(interval, byDay);
            expectedCounts.put(interval, counts);
        }
        var sources = new ArrayList<InstrumentSource>();
        for (String symbol : targetSymbols) {
            Instrument instrument = instruments.activeInstrumentBySymbol("NSE", symbol).orElse(null);
            String token = instrument == null ? null : instrument.symbolToken();
            boolean resolved = instrument != null && "NSE".equals(instrument.exchange())
                    && symbol.equals(instrument.tradingSymbol())
                    && token != null && token.matches("[0-9]{1,12}");
            if (!resolved) {
                sources.add(new InstrumentSource(symbol, instrument == null ? null : instrument.id(),
                        token, false, Map.of(), Map.of(), null, List.of()));
                continue;
            }
            var quality = new HashMap<String, Map<LocalDate, IntradayCoverageCalculator.SlotQuality>>();
            for (String interval : INTERVALS) {
                quality.put(interval, qualityByDay(ownerSubject, token, interval, rangeStart, rangeEnd,
                        expectedSlots.get(interval)));
            }
            sources.add(new InstrumentSource(symbol, instrument.id(), token, true, Map.of(),
                    retryStateByInterval(ownerSubject, token), lastCandleTime(ownerSubject, token),
                    recentFailures(ownerSubject, token, from, to), quality));
        }
        return assemble(from, to, generatedAt, expectedCounts, sources);
    }

    /** Expected candle count per trading session per interval, from the exchange calendar. */
    public Map<String, Map<LocalDate, Integer>> expectedByInterval(LocalDate from, LocalDate to) {
        var expectedByInterval = new HashMap<String, Map<LocalDate, Integer>>();
        for (String interval : INTERVALS) {
            var hci = HistoricalCandleInterval.valueOf(interval);
            var expected = new HashMap<LocalDate, Integer>();
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                if (!calendar.isTradingDay(day)) continue;
                int slots = calendar.expectedSlots(day, hci).size();
                if (slots > 0) expected.put(day, slots);
            }
            expectedByInterval.put(interval, expected);
        }
        return expectedByInterval;
    }

    /**
     * Pure assembly of the coverage report from expected-by-interval and per-instrument sources. No DB
     * or clock access, so the classification and rollup logic is fully unit-testable.
     */
    public static CoverageReport assemble(LocalDate from, LocalDate to, Instant generatedAt,
            Map<String, Map<LocalDate, Integer>> expectedByInterval, List<InstrumentSource> sources) {
        var instrumentDtos = new ArrayList<InstrumentCoverageDto>();
        var unresolved = new ArrayList<String>();
        var snapshotKeys = new ArrayList<IntradayCoverageCalculator.InstrumentIntervalKey>();
        int fully = 0, partial = 0, missing = 0;
        long requestedSessions = 0, completeSessions = 0, eligibleSessions = 0;

        for (InstrumentSource source : sources) {
            if (!source.resolved()) {
                unresolved.add(source.symbol());
                instrumentDtos.add(new InstrumentCoverageDto(source.instrumentId(), source.symbol(),
                        source.token(), "UNRESOLVED", List.of(), Map.of(), null, List.of()));
                continue;
            }
            var intervalDtos = new ArrayList<IntervalDto>();
            long instrumentRequested = 0, instrumentEligible = 0, instrumentPresent = 0;
            boolean anomalous = false;
            for (String interval : INTERVALS) {
                var present = source.presentByInterval().getOrDefault(interval, Map.of());
                var expected = expectedByInterval.getOrDefault(interval, Map.of());
                var quality = source.qualityByInterval().get(interval);
                var cov = quality == null ? IntradayCoverageCalculator.coverage(interval, expected, present)
                        : IntradayCoverageCalculator.qualifiedCoverage(interval, expected, quality);
                snapshotKeys.add(new IntradayCoverageCalculator.InstrumentIntervalKey(source.token(), interval, cov));
                intervalDtos.add(toDto(cov));
                requestedSessions += cov.requestedSessions();
                completeSessions += cov.completeSessions();
                eligibleSessions += cov.eligibleSessions();
                instrumentRequested += cov.requestedSessions();
                instrumentEligible += cov.eligibleSessions();
                instrumentPresent += cov.presentTotal();
                anomalous |= cov.anomalousSessions() > 0;
            }
            if (instrumentPresent == 0 && instrumentRequested > 0) missing++;
            else if (instrumentRequested > 0 && instrumentEligible == instrumentRequested && !anomalous) fully++;
            else partial++;
            instrumentDtos.add(new InstrumentCoverageDto(source.instrumentId(), source.symbol(),
                    source.token(), "RESOLVED", intervalDtos, source.retryStateByInterval(),
                    source.lastCandleTime(), source.recentFailures()));
        }

        String snapshotId = IntradayCoverageCalculator.eligibleSnapshotId(from + "/" + to, snapshotKeys);
        return new CoverageReport("minttick.intraday.coverage.v1", from.toString(), to.toString(),
                OffsetDateTime.ofInstant(generatedAt, ZoneOffset.UTC).toString(),
                sources.size(), sources.size() - unresolved.size(), List.copyOf(unresolved),
                fully, partial, missing,
                (int) requestedSessions, (int) completeSessions, (int) eligibleSessions,
                snapshotId, List.copyOf(instrumentDtos));
    }

    private Map<LocalDate, IntradayCoverageCalculator.SlotQuality> qualityByDay(
            String owner, String token, String interval, Instant from, Instant until,
            Map<LocalDate, Set<Instant>> expected) {
        var result = new HashMap<LocalDate, IntradayCoverageCalculator.SlotQuality>();
        jdbc.query("""
                SELECT candle_time, volume
                  FROM owner_private_intraday_candle
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=? AND interval=?
                   AND candle_time>=? AND candle_time<?
                """, (java.sql.ResultSet rs) -> {
                    Instant at = rs.getObject("candle_time", OffsetDateTime.class).toInstant();
                    LocalDate day = at.atZone(IST).toLocalDate();
                    var previous = result.getOrDefault(day, new IntradayCoverageCalculator.SlotQuality(0, 0, 0));
                    result.put(day, previous.add(expected.getOrDefault(day, Set.of()).contains(at),
                            rs.getLong("volume") > 0));
                }, owner, token, interval, utc(from), utc(until));
        return result;
    }

    private Map<String, String> retryStateByInterval(String owner, String token) {
        var result = new HashMap<String, String>();
        jdbc.query("""
                SELECT interval,status FROM owner_private_intraday_cursor
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                """, (java.sql.ResultSet rs) -> {
                    result.put(rs.getString("interval"), rs.getString("status"));
                }, owner, token);
        return result;
    }

    private String lastCandleTime(String owner, String token) {
        OffsetDateTime last = jdbc.queryForObject("""
                SELECT max(candle_time) FROM owner_private_intraday_candle
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                """, OffsetDateTime.class, owner, token);
        return last == null ? null : last.toInstant().toString();
    }

    private List<FailureDto> recentFailures(String owner, String token, LocalDate from, LocalDate to) {
        return jdbc.query("""
                SELECT interval,date_from,date_through,status,error_code
                  FROM owner_private_intraday_history_window
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                   AND status IN ('FAILED','INCOMPLETE')
                   AND date_through>=? AND date_from<=?
                 ORDER BY attempted_at DESC LIMIT 20
                """, (rs, i) -> new FailureDto(rs.getString("interval"),
                    rs.getObject("date_from", LocalDate.class).toString(),
                    rs.getObject("date_through", LocalDate.class).toString(),
                    rs.getString("status"), rs.getString("error_code")),
                owner, token, from, to);
    }

    private static IntervalDto toDto(IntradayCoverageCalculator.IntervalCoverage cov) {
        var sessions = new ArrayList<SessionDto>(cov.sessions().size());
        for (var s : cov.sessions()) {
            sessions.add(new SessionDto(s.date().toString(), s.expected(), s.present(), s.missing(),
                    s.duplicate(), s.complete(), s.eligible(), s.anomalous(), s.offCalendar(), s.zeroVolume()));
        }
        return new IntervalDto(cov.interval(), cov.requestedSessions(), cov.completeSessions(),
                cov.eligibleSessions(), cov.anomalousSessions(), cov.expectedTotal(), cov.presentTotal(),
                cov.missingTotal(), cov.coveragePercent(), sessions);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
