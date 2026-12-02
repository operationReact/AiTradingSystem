package in.aitradingsystem.provider.upstox;

import in.aitradingsystem.instrument.Instrument;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Owner-scoped Upstox daily archive; never reads or writes shared market candles. */
@Repository
public class OwnerPrivateDailyHistoryRepository {
    // A 10-year request can legitimately contain more than 1,000 NSE sessions.
    // Keep a defensive ceiling above the ~2,600-session calendar maximum.
    private static final int MAX_EXPECTED_SESSIONS_PER_WINDOW = 3_000;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public OwnerPrivateDailyHistoryRepository(JdbcTemplate jdbc, PlatformTransactionManager tx) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(tx);
    }

    public record DailyBar(LocalDate sessionDate, Instant candleTime, BigDecimal open,
            BigDecimal high, BigDecimal low, BigDecimal close, long volume) {}

    public record Window(LocalDate from, LocalDate through) {}

    /**
     * Plan the newest decade first, then work backward to the configured start.
     * Failed, incomplete or abandoned windows get at most ten spaced attempts. Once the
     * historical range is exhausted, refresh the latest 31-day window daily.
     */
    public Optional<Window> nextWindow(String owner, String isin, LocalDate floor,
            LocalDate through, Instant now) {
        validateOwner(owner);
        if (isin == null || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                || floor == null || through == null || now == null || floor.isAfter(through)) {
            throw new IllegalArgumentException("Invalid owner-private history window plan");
        }
        List<Window> retry = jdbc.query("""
            SELECT date_from,date_through FROM owner_private_daily_history_window
             WHERE owner_subject=? AND exchange='NSE' AND isin=?
               AND status IN ('FAILED','INCOMPLETE','RUNNING') AND attempt_count < 10
               AND attempted_at < ?
             ORDER BY attempted_at,date_from LIMIT 1
            """, (rs, row) -> new Window(rs.getObject("date_from", LocalDate.class),
                    rs.getObject("date_through", LocalDate.class)), owner, isin, utc(now.minusSeconds(900)));
        if (!retry.isEmpty()) return Optional.of(retry.getFirst());

        LocalDate earliest = jdbc.queryForObject("""
            SELECT min(date_from) FROM owner_private_daily_history_window
             WHERE owner_subject=? AND exchange='NSE' AND isin=?
            """, LocalDate.class, owner, isin);
        if (earliest == null) {
            return Optional.of(new Window(max(floor, through.minusDays(3650)), through));
        }
        if (earliest.isAfter(floor)) {
            LocalDate nextThrough = earliest.minusDays(1);
            return Optional.of(new Window(max(floor, nextThrough.minusDays(3650)), nextThrough));
        }

        LocalDate tailFrom = max(floor, through.minusDays(30));
        List<Instant> tailAttempts = jdbc.query("""
            SELECT max(attempted_at) FROM owner_private_daily_history_window
             WHERE owner_subject=? AND exchange='NSE' AND isin=? AND date_from=? AND date_through=?
            """, (rs, row) -> {
                OffsetDateTime value = rs.getObject(1, OffsetDateTime.class);
                return value == null ? null : value.toInstant();
            }, owner, isin, tailFrom, through);
        Instant lastTailAttempt = tailAttempts.isEmpty() ? null : tailAttempts.getFirst();
        if (lastTailAttempt == null || lastTailAttempt.isBefore(now.minusSeconds(86_400))) {
            return Optional.of(new Window(tailFrom, through));
        }
        return Optional.empty();
    }

    public boolean claim(String owner, String isin, LocalDate from, LocalDate through, Instant now) {
        validateOwner(owner);
        if (isin == null || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                || from == null || through == null || from.isAfter(through) || now == null) {
            throw new IllegalArgumentException("Invalid owner-private daily history claim");
        }
        Boolean claimed = transaction.execute(status -> {
            boolean rateSlot = jdbc.query("""
                INSERT INTO owner_private_daily_acquisition_limit(owner_subject,last_started_at)
                VALUES (?,?)
                ON CONFLICT(owner_subject) DO UPDATE SET last_started_at=EXCLUDED.last_started_at
                 WHERE owner_private_daily_acquisition_limit.last_started_at < ?
                RETURNING owner_subject
                """, (rs, row) -> rs.getString(1), owner, utc(now), utc(now.minusSeconds(2))).size() == 1;
            if (!rateSlot) return false;
            return jdbc.query("""
                INSERT INTO owner_private_daily_history_window
                  (owner_subject,exchange,isin,date_from,date_through,attempted_at,attempt_count,status)
                VALUES (?,'NSE',?,?,?, ?,1,'RUNNING')
                ON CONFLICT (owner_subject,exchange,isin,date_from,date_through)
                DO UPDATE SET attempted_at=EXCLUDED.attempted_at,completed_at=NULL,
                              attempt_count=owner_private_daily_history_window.attempt_count+1,
                              status='RUNNING',expected_sessions=NULL,received_sessions=NULL,error_code=NULL
                 WHERE owner_private_daily_history_window.attempted_at < ?
                   AND owner_private_daily_history_window.attempt_count < 10
                RETURNING isin
                """, (rs, row) -> rs.getString(1), owner, isin, from, through,
                    utc(now), utc(now.minusSeconds(900))).size() == 1;
        });
        return Boolean.TRUE.equals(claimed);
    }

    public void finish(String owner, Instrument instrument, String isin, LocalDate from,
            LocalDate through, Instant attemptedAt, Instant fetchedAt, List<DailyBar> bars,
            int expectedSessions, boolean complete) {
        finish(owner, instrument, isin, from, through, attemptedAt, fetchedAt, bars,
                expectedSessions, complete, null);
    }

    public void finish(String owner, Instrument instrument, String isin, LocalDate from,
            LocalDate through, Instant attemptedAt, Instant fetchedAt, List<DailyBar> bars,
            int expectedSessions, boolean complete, String qualityErrorCode) {
        validateOwner(owner);
        if (instrument == null || !"NSE".equals(instrument.exchange())
                || instrument.id() < 1 || instrument.tradingSymbol() == null
                || instrument.symbolToken() == null || instrument.catalogueVersion() == null
                || isin == null || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                || bars == null || expectedSessions < 0
                || expectedSessions > MAX_EXPECTED_SESSIONS_PER_WINDOW
                || bars.size() > expectedSessions || fetchedAt == null || attemptedAt == null
                || qualityErrorCode != null && !qualityErrorCode.matches("[A-Z0-9_]{1,80}")) {
            throw new IllegalArgumentException("Invalid owner-private daily history result");
        }
        transaction.executeWithoutResult(status -> {
            for (DailyBar bar : bars) {
                jdbc.update("""
                    INSERT INTO owner_private_daily_candle
                      (owner_subject,exchange,instrument_id,trading_symbol,symbol_token,catalogue_version,
                       isin,upstox_instrument_key,interval,session_date,candle_time,open_price,high_price,
                       low_price,close_price,volume,source,fetched_at)
                    VALUES (?,'NSE',?,?,?,?,?,'NSE_EQ|'||?,'ONE_DAY',?,?,?,?,?,?,?,'UPSTOX_OWNER_PRIVATE',?)
                    ON CONFLICT (owner_subject,exchange,isin,session_date)
                    DO UPDATE SET instrument_id=EXCLUDED.instrument_id,
                      trading_symbol=EXCLUDED.trading_symbol,symbol_token=EXCLUDED.symbol_token,
                      catalogue_version=EXCLUDED.catalogue_version,
                      upstox_instrument_key=EXCLUDED.upstox_instrument_key,
                      candle_time=EXCLUDED.candle_time,open_price=EXCLUDED.open_price,
                      high_price=EXCLUDED.high_price,low_price=EXCLUDED.low_price,
                      close_price=EXCLUDED.close_price,volume=EXCLUDED.volume,fetched_at=EXCLUDED.fetched_at
                    """, owner, instrument.id(), instrument.tradingSymbol(), instrument.symbolToken(),
                    instrument.catalogueVersion(), isin, isin, bar.sessionDate(), utc(bar.candleTime()),
                    bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(), utc(fetchedAt));
            }
            int updated = jdbc.update("""
                UPDATE owner_private_daily_history_window
                   SET status=?,completed_at=?,expected_sessions=?,received_sessions=?,error_code=?
                 WHERE owner_subject=? AND exchange='NSE' AND isin=? AND date_from=? AND date_through=?
                   AND attempted_at=? AND status='RUNNING'
                """, complete ? "SUCCEEDED" : "INCOMPLETE", utc(fetchedAt), expectedSessions,
                bars.size(), qualityErrorCode, owner, isin, from, through, utc(attemptedAt));
            if (updated != 1) throw new IllegalStateException("Owner-private daily history claim expired");
        });
    }

    public void fail(String owner, String isin, LocalDate from, LocalDate through,
            Instant attemptedAt, String reasonCode) {
        validateOwner(owner);
        String safe = reasonCode != null && reasonCode.matches("[A-Z0-9_]{1,80}")
                ? reasonCode : "UPSTOX_READ_UNAVAILABLE";
        jdbc.update("""
            UPDATE owner_private_daily_history_window SET status='FAILED',completed_at=now(),error_code=?
             WHERE owner_subject=? AND exchange='NSE' AND isin=? AND date_from=? AND date_through=?
               AND attempted_at=? AND status='RUNNING'
            """, safe, owner, isin, from, through, utc(attemptedAt));
    }

    public long count(String owner, String isin, LocalDate from, LocalDate through) {
        validateOwner(owner);
        Long value = jdbc.queryForObject("""
            SELECT count(*) FROM owner_private_daily_candle
             WHERE owner_subject=? AND exchange='NSE' AND isin=?
               AND session_date BETWEEN ? AND ?
            """, Long.class, owner, isin, from, through);
        return value == null ? 0 : value;
    }

    private static OffsetDateTime utc(Instant value) {
        return OffsetDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private static LocalDate max(LocalDate left, LocalDate right) {
        return left.isAfter(right) ? left : right;
    }

    private static void validateOwner(String owner) {
        if (owner == null || owner.isBlank() || owner.length() > 200)
            throw new IllegalArgumentException("Owner binding required");
    }
}
