package in.aitradingsystem.marketdata;

import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Strictly owner-private source archive; never writes to or reads from market_candle.
 * Only OwnerPrivateIntradayController is permitted to return these persisted rows.
 */
@Repository
public class OwnerPrivateIntradayRepository {
    private final JdbcTemplate jdbc;

    public OwnerPrivateIntradayRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Atomic per-token 12-hour claim across restarted workers and replicas. */
    public boolean claim(String owner, String token, String interval, Instant now) {
        return claim(owner, token, interval, now, Duration.ofHours(12));
    }

    /**
     * One owner-private claim per instrument/interval and bounded cooldown.
     * A session-aware worker can recheck actual provider bars after a new
     * interval closes; a concurrent replica cannot race the same claim.
     */
    public boolean claim(String owner, String token, String interval, Instant now,
                         Duration minimumSpacing) {
        check(owner, token, interval);
        if (now == null || minimumSpacing == null ||
                minimumSpacing.compareTo(Duration.ofMinutes(5)) < 0 ||
                minimumSpacing.compareTo(Duration.ofHours(12)) > 0) {
            throw new IllegalArgumentException("Invalid intraday query cooldown");
        }
        return jdbc.query("""
                INSERT INTO owner_private_intraday_cursor
                  (owner_subject,exchange,symbol_token,interval,attempted_at,status)
                VALUES (?,'NSE',?,?,?,'RUNNING')
                ON CONFLICT(owner_subject,exchange,symbol_token,interval)
                DO UPDATE SET attempted_at=EXCLUDED.attempted_at,
                              status='RUNNING',received_rows=0,error_code=NULL
                 WHERE owner_private_intraday_cursor.attempted_at < ?
                RETURNING symbol_token
                """, (rs, i) -> rs.getString(1),
                owner, token, interval, utc(now), utc(now.minus(minimumSpacing))).size() == 1;
    }

    @Transactional
    public void save(String owner, String token, String symbol, String interval,
                     LocalDate through, Instant at,
                     List<HistoricalCandleParser.CandleValues> values) {
        check(owner, token, interval);
        if (symbol == null || !symbol.matches("[A-Z0-9&._-]{1,100}")
                || values == null || values.size() > 2000) {
            throw new IllegalArgumentException("Invalid owner intraday rows");
        }
        upsertValues(owner, token, symbol, interval, at, values);
        jdbc.update("""
                UPDATE owner_private_intraday_cursor
                   SET status=?,completed_through=?,received_rows=?,error_code=NULL
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=? AND interval=?
                """, values.isEmpty() ? "EMPTY" : "SUCCEEDED",
                through, values.size(), owner,token,interval);
    }

    /** Atomic durable claim for a fixed historical window, separate from live rolling claims. */
    public boolean claimHistory(String owner, String token, String interval,
            LocalDate from, LocalDate through, Instant now) {
        check(owner, token, interval);
        return jdbc.query("""
                INSERT INTO owner_private_intraday_history_window
                  (owner_subject,exchange,symbol_token,interval,date_from,date_through,attempted_at,status)
                VALUES (?,'NSE',?,?,?,?,?,'RUNNING')
                ON CONFLICT(owner_subject,exchange,symbol_token,interval,date_from,date_through)
                DO UPDATE SET attempted_at=EXCLUDED.attempted_at,status='RUNNING',error_code=NULL
                 WHERE owner_private_intraday_history_window.status <> 'SUCCEEDED'
                   AND owner_private_intraday_history_window.attempted_at < ?
                RETURNING symbol_token
                """, (rs, i) -> rs.getString(1),
                owner, token, interval, from, through, utc(now), utc(now.minus(Duration.ofHours(12)))).size() == 1;
    }

    @Transactional
    public void saveHistory(String owner, String token, String symbol, String interval,
            LocalDate from, LocalDate through, Instant now,
            List<HistoricalCandleParser.CandleValues> values, int expected, int present) {
        check(owner, token, interval);
        if (symbol == null || !symbol.matches("[A-Z0-9&._-]{1,100}") || values == null
                || values.size() > 2000 || expected < 1 || present < 0 || present > expected) {
            throw new IllegalArgumentException("Invalid private history evidence");
        }
        int changed = jdbc.update("""
                UPDATE owner_private_intraday_history_window
                   SET status=?,expected_slots=?,present_slots=?,error_code=NULL
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=? AND interval=?
                   AND date_from=? AND date_through=? AND attempted_at=? AND status='RUNNING'
                """, expected == present ? "SUCCEEDED" : "INCOMPLETE", expected, present,
                owner, token, interval, from, through, utc(now));
        if (changed != 1) throw new IllegalStateException("Private history claim no longer active");
        upsertValues(owner, token, symbol, interval, now, values);
    }

    public void failHistory(String owner, String token, String interval,
            LocalDate from, LocalDate through, Instant now, String reasonCode) {
        check(owner, token, interval);
        String safe = reasonCode != null && reasonCode.matches("[A-Z0-9_]{1,64}")
                ? reasonCode : "PROVIDER_FAILURE_UNSPECIFIED";
        jdbc.update("""
                UPDATE owner_private_intraday_history_window
                   SET status='FAILED',error_code=?
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=? AND interval=?
                   AND date_from=? AND date_through=? AND attempted_at=? AND status='RUNNING'
                """, safe, owner, token, interval, from, through, utc(now));
    }

    private void upsertValues(String owner, String token, String symbol, String interval, Instant at,
            List<HistoricalCandleParser.CandleValues> values) {
        for (var candle : values) {
            jdbc.update("""
                    INSERT INTO owner_private_intraday_candle
                      (owner_subject,exchange,symbol_token,trading_symbol,interval,candle_time,
                       open_price,high_price,low_price,close_price,volume,source,fetched_at)
                    VALUES (?,'NSE',?,?,?,?,?,?,?,?,?,'ANGEL_ONE_OWNER_PRIVATE',?)
                    ON CONFLICT(owner_subject,exchange,symbol_token,interval,candle_time)
                    DO UPDATE SET open_price=EXCLUDED.open_price,high_price=EXCLUDED.high_price,
                      low_price=EXCLUDED.low_price,close_price=EXCLUDED.close_price,
                      volume=EXCLUDED.volume,fetched_at=EXCLUDED.fetched_at
                    """, owner,token,symbol,interval,utc(candle.candleTime()),
                    candle.open(),candle.high(),candle.low(),candle.close(),
                    candle.volume(),utc(at));
        }
    }

    /**
     * Records the sanitized upstream reason for a failed window. The code is a stable identifier (for example
     * HTTP_403 or AB1021), never provider text, a token or a stack trace.
     */
    public void failed(String owner, String token, String interval, String reasonCode) {
        check(owner,token,interval);
        String safe = reasonCode != null && reasonCode.matches("[A-Z0-9_]{1,64}") ? reasonCode : "PROVIDER_FAILURE_UNSPECIFIED";
        jdbc.update("""
                UPDATE owner_private_intraday_cursor
                   SET status='FAILED',error_code=?
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=? AND interval=?
                """,safe,owner,token,interval);
    }

    /**
     * Returns at most {@link #MAX_READ_ROWS} rows ascending by time. The read fetches one extra row so
     * callers can detect an overflowing range and fail closed rather than present a truncated archive
     * as complete.
     */
    public static final int MAX_RESPONSE_ROWS = 500;
    static final int MAX_READ_ROWS = MAX_RESPONSE_ROWS + 1;

    public List<CustomerMarketCandleController.CustomerCandle> candles(
            String owner, String token, String interval, Instant from, Instant until) {
        check(owner,token,interval);
        return jdbc.query("""
                SELECT candle_time,open_price,high_price,low_price,close_price,
                       volume,fetched_at
                  FROM owner_private_intraday_candle
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                   AND interval=? AND candle_time>=? AND candle_time<?
                 ORDER BY candle_time ASC LIMIT ?
                """, (rs,i)-> new CustomerMarketCandleController.CustomerCandle(
                    rs.getObject("candle_time",OffsetDateTime.class).toInstant(),
                    rs.getBigDecimal("open_price"),rs.getBigDecimal("high_price"),
                    rs.getBigDecimal("low_price"),rs.getBigDecimal("close_price"),
                    rs.getLong("volume"),"ANGEL_ONE_OWNER_PRIVATE",
                    rs.getObject("fetched_at",OffsetDateTime.class).toInstant()),
                owner,token,interval,utc(from),utc(until),MAX_READ_ROWS);
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant,ZoneOffset.UTC);
    }

    private static void check(String owner, String token, String interval) {
        if (owner == null || owner.isBlank() || owner.length() > 200
                || token == null || !token.matches("[0-9]{1,12}")
                || !("FIVE_MINUTE".equals(interval)||"ONE_HOUR".equals(interval))) {
            throw new IllegalArgumentException("Invalid owner-private research identity");
        }
    }
}
