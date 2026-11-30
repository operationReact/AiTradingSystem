package in.aitradingsystem.marketdata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure, side-effect-free derivation of intraday historical coverage from the exchange calendar
 * (expected candles per trading session) and the actual unique candles present in the owner-private
 * archive. No database, clock or provider access, so it is fully unit-testable.
 *
 * <p>Coverage is derived from the candle table itself, never from a cached counter: expected is the
 * calendar truth for a session/interval, present is the actual unique stored count. Candle-level
 * duplicates are structurally impossible (the archive primary key is unique per
 * owner/token/interval/candle_time), so {@code duplicate} is reported as a guaranteed zero rather
 * than silently assumed.
 */
public final class IntradayCoverageCalculator {
    private IntradayCoverageCalculator() {}

    /** One trading session's coverage for one interval. {@code present} is the actual unique count. */
    public record SessionCoverage(LocalDate date, int expected, int present, int offCalendar, int zeroVolume) {
        public SessionCoverage(LocalDate date, int expected, int present) {
            this(date, expected, present, 0, 0);
        }
        public int missing() { return Math.max(0, expected - present); }
        public int duplicate() { return 0; }
        /** A session with every expected candle present (and none beyond, which would be a data fault). */
        public boolean complete() { return expected > 0 && present == expected && offCalendar == 0 && zeroVolume == 0; }
        /** Present exceeds the calendar expectation: a data-integrity fault, never eligible. */
        public boolean anomalous() { return present > expected || offCalendar > 0; }
        /** Eligible for strategy warmup/backtesting only when the session is exactly complete. */
        public boolean eligible() { return complete(); }
    }

    /** Coverage rollup for one interval across the requested sessions, ordered by date. */
    public record IntervalCoverage(String interval, List<SessionCoverage> sessions) {
        public IntervalCoverage {
            sessions = List.copyOf(sessions);
        }
        public int requestedSessions() { return (int) sessions.stream().filter(s -> s.expected() > 0).count(); }
        public int completeSessions() { return (int) sessions.stream().filter(SessionCoverage::complete).count(); }
        public int eligibleSessions() { return (int) sessions.stream().filter(SessionCoverage::eligible).count(); }
        public int anomalousSessions() { return (int) sessions.stream().filter(SessionCoverage::anomalous).count(); }
        public long expectedTotal() { return sessions.stream().mapToLong(SessionCoverage::expected).sum(); }
        public long presentTotal() { return sessions.stream().mapToLong(s -> Math.min(s.present(), s.expected())).sum(); }
        public long missingTotal() { return sessions.stream().mapToLong(SessionCoverage::missing).sum(); }
        /** Coverage percentage from actual expected and present data; 0 when nothing is expected. */
        public double coveragePercent() {
            long expected = expectedTotal();
            return expected == 0 ? 0.0 : (presentTotal() * 10000L / expected) / 100.0;
        }
    }

    /**
     * Build an interval coverage from the calendar's expected candle count per trading session and the
     * actual unique candle count per session. Only sessions present in {@code expectedByDay} (trading
     * days with a positive expectation) are reported; a day absent from {@code presentByDay} counts as
     * zero present (fully missing), never skipped.
     */
    public static IntervalCoverage coverage(String interval,
            Map<LocalDate, Integer> expectedByDay, Map<LocalDate, Integer> presentByDay) {
        if (interval == null || interval.isBlank()) throw new IllegalArgumentException("interval is required");
        var ordered = new TreeMap<>(expectedByDay);
        var sessions = new ArrayList<SessionCoverage>(ordered.size());
        for (var entry : ordered.entrySet()) {
            int expected = entry.getValue() == null ? 0 : entry.getValue();
            if (expected <= 0) continue;
            int present = presentByDay.getOrDefault(entry.getKey(), 0);
            if (present < 0) present = 0;
            sessions.add(new SessionCoverage(entry.getKey(), expected, present));
        }
        return new IntervalCoverage(interval, sessions);
    }

    /** Exact-slot, positive-volume counts; zero-volume bars remain stored but are not qualifying. */
    public record SlotQuality(int present, int offCalendar, int zeroVolume) {
        public SlotQuality add(boolean expected, boolean positiveVolume) {
            return !expected ? new SlotQuality(present, offCalendar + 1, zeroVolume)
                    : positiveVolume ? new SlotQuality(present + 1, offCalendar, zeroVolume)
                    : new SlotQuality(present, offCalendar, zeroVolume + 1);
        }
    }

    public static IntervalCoverage qualifiedCoverage(String interval,
            Map<LocalDate, Integer> expectedByDay, Map<LocalDate, SlotQuality> qualityByDay) {
        var dates = new java.util.TreeSet<>(expectedByDay.keySet());
        dates.addAll(qualityByDay.keySet());
        var sessions = new ArrayList<SessionCoverage>();
        for (LocalDate date : dates) {
            int expected = expectedByDay.getOrDefault(date, 0);
            var q = qualityByDay.getOrDefault(date, new SlotQuality(0, 0, 0));
            if (expected > 0 || q.offCalendar() > 0) {
                sessions.add(new SessionCoverage(date, expected, q.present(), q.offCalendar(), q.zeroVolume()));
            }
        }
        return new IntervalCoverage(interval, sessions);
    }

    /**
     * Deterministic eligible-snapshot identifier: a SHA-256 over a canonical, order-stable encoding of
     * the coverage inputs. Identical coverage yields an identical id; any change in expected or present
     * for any session changes it. This is an evidence fingerprint, not a trading authorization.
     */
    public static String eligibleSnapshotId(String range, List<InstrumentIntervalKey> keys) {
        var canonical = new StringBuilder(range).append('\n');
        keys.stream().sorted().forEach(k -> canonical.append(k.canonical()).append('\n'));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            var hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /** Canonical per-(instrument,interval) contribution to the snapshot fingerprint. */
    public record InstrumentIntervalKey(String token, String interval, IntervalCoverage coverage)
            implements Comparable<InstrumentIntervalKey> {
        public String canonical() {
            var sb = new StringBuilder(token).append('|').append(interval).append('|');
            for (var s : coverage.sessions()) {
                sb.append(s.date()).append(':').append(s.expected()).append('/').append(s.present()).append('/').append(s.offCalendar()).append('/').append(s.zeroVolume()).append(';');
            }
            return sb.toString();
        }
        @Override public int compareTo(InstrumentIntervalKey other) {
            int byToken = token.compareTo(other.token);
            return byToken != 0 ? byToken : interval.compareTo(other.interval);
        }
    }
}
