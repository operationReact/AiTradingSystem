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
     * Cursor-paginated ascending read. {@code candle_time} is unique within one owner/token/interval
     * series (enforced by the primary key), so it is a stable, deterministic cursor: no gaps and no
     * duplicates across pages. A range larger than one page is served through successive cursors rather
     * than silently truncated.
     */
    public static final int MAX_RESPONSE_ROWS = 500;

    /** One page of archived candles plus whether a further page exists beyond it. */
    public record CandleSlice(List<CustomerMarketCandleController.CustomerCandle> items, boolean hasNext) {}

    /**
     * @param after exclusive lower bound cursor (the {@code candleTime} of the last row already seen),
     *              or {@code null} for the first page. Must lie within {@code [from, until)} when present.
     * @param pageSize 1..{@link #MAX_RESPONSE_ROWS}.
     */
    public CandleSlice candles(String owner, String token, String interval,
            Instant from, Instant until, Instant after, int pageSize) {
        check(owner,token,interval);
        if (pageSize < 1 || pageSize > MAX_RESPONSE_ROWS) {
            throw new IllegalArgumentException("Invalid archive page size");
        }
        if (after != null && (after.isBefore(from) || !after.isBefore(until))) {
            throw new IllegalArgumentException("Archive cursor is outside the requested range");
        }
        Instant lowerInclusive = after == null ? from : null;
        Instant lowerExclusive = after;
        var rows = jdbc.query("""
                SELECT candle_time,open_price,high_price,low_price,close_price,
                       volume,fetched_at
                  FROM owner_private_intraday_candle
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                   AND interval=? AND candle_time<?
                   AND (?::timestamptz IS NULL OR candle_time>=?)
                   AND (?::timestamptz IS NULL OR candle_time>?)
                 ORDER BY candle_time ASC LIMIT ?
                """, (rs,i)-> new CustomerMarketCandleController.CustomerCandle(
                    rs.getObject("candle_time",OffsetDateTime.class).toInstant(),
                    rs.getBigDecimal("open_price"),rs.getBigDecimal("high_price"),
                    rs.getBigDecimal("low_price"),rs.getBigDecimal("close_price"),
                    rs.getLong("volume"),"ANGEL_ONE_OWNER_PRIVATE",
                    rs.getObject("fetched_at",OffsetDateTime.class).toInstant()),
                owner,token,interval,utc(until),
                tsOrNull(lowerInclusive),tsOrNull(lowerInclusive),
                tsOrNull(lowerExclusive),tsOrNull(lowerExclusive),
                pageSize + 1);
        boolean hasNext = rows.size() > pageSize;
        return new CandleSlice(hasNext ? rows.subList(0, pageSize) : rows, hasNext);
    }

    /** Total archived candle count in {@code [from, until)}; the denominator for pagination. */
    public long countCandles(String owner, String token, String interval, Instant from, Instant until) {
        check(owner,token,interval);
        Long count = jdbc.queryForObject("""
                SELECT count(*) FROM owner_private_intraday_candle
                 WHERE owner_subject=? AND exchange='NSE' AND symbol_token=?
                   AND interval=? AND candle_time>=? AND candle_time<?
                """, Long.class, owner,token,interval,utc(from),utc(until));
        return count == null ? 0L : count;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant,ZoneOffset.UTC);
    }

    private static OffsetDateTime tsOrNull(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant,ZoneOffset.UTC);
    }

    private static void check(String owner, String token, String interval) {
        if (owner == null || owner.isBlank() || owner.length() > 200
                || token == null || !token.matches("[0-9]{1,12}")
                || !("FIVE_MINUTE".equals(interval)||"ONE_HOUR".equals(interval))) {
            throw new IllegalArgumentException("Invalid owner-private research identity");
        }
    }
}
