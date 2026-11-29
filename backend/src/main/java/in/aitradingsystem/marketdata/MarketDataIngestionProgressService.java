package in.aitradingsystem.marketdata;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only progress projection over the canonical candle and backfill ledgers. */
@Service
public class MarketDataIngestionProgressService {
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9][A-Z0-9&._-]{0,39}");
    private static final Set<String> CATEGORIES = Set.of("NIFTY100", "NIFTYMIDCAP150", "NIFTYSMALLCAP250");
    private final JdbcTemplate jdbc;

    public MarketDataIngestionProgressService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Target(String category, String symbol, String series, String companyName, String isin) {}
    public record Request(String snapshotId, LocalDate fromDate, LocalDate throughDate, List<Target> targets) {}
    public record Item(String category, String symbol, String series, String companyName, String isin,
            boolean instrumentMapped, long storedCandles, LocalDate firstStoredDate, LocalDate lastStoredDate,
            long succeededAttempts, long failedAttempts, long runningAttempts,
            String latestRunStatus, LocalDate latestRunFromDate, LocalDate latestRunThroughDate,
            Instant latestRunUpdatedAt, String latestErrorCode) {}
    public record Response(Instant generatedAt, String snapshotId, LocalDate fromDate, LocalDate throughDate,
            int targetStocks, int mappedStocks, int stocksWithCandles, int stocksWithSuccessfulRuns,
            long storedCandles, long succeededAttempts, long failedAttempts, long runningAttempts,
            int publishedRows, int excludedReitRows, List<Item> items) {}

    public Response read(Request request) {
        validate(request);
        List<Target> targets = List.copyOf(request.targets());
        String values = String.join(",", java.util.Collections.nCopies(targets.size(), "(?,?,?,?,?)"));
        String sql = """
                WITH target(category, symbol, series, company_name, isin) AS (VALUES %s),
                symbols AS (
                    SELECT category, symbol, series, company_name, isin,
                           symbol || '-' || series AS trading_symbol
                      FROM target
                ), candles AS (
                    SELECT c.trading_symbol, count(*) AS candle_count,
                           min(timezone('Asia/Kolkata', c.candle_time)::date) AS first_date,
                           max(timezone('Asia/Kolkata', c.candle_time)::date) AS last_date
                      FROM market_candle c JOIN symbols s USING (trading_symbol)
                     WHERE c.exchange = 'NSE' AND c.interval = 'ONE_DAY'
                       AND c.candle_time >= ? AND c.candle_time < ?
                     GROUP BY c.trading_symbol
                ), run_counts AS (
                    SELECT r.trading_symbol,
                           count(*) FILTER (WHERE r.status = 'SUCCEEDED') AS succeeded,
                           count(*) FILTER (WHERE r.status = 'FAILED' OR r.status = 'PARTIAL') AS failed,
                           count(*) FILTER (WHERE r.status = 'RUNNING') AS running
                      FROM candle_backfill_run r JOIN symbols s USING (trading_symbol)
                     WHERE r.exchange = 'NSE' AND r.interval = 'ONE_DAY'
                       AND r.from_date <= ? AND r.to_date >= ?
                     GROUP BY r.trading_symbol
                ), latest AS (
                    SELECT DISTINCT ON (r.trading_symbol) r.trading_symbol, r.status,
                           r.from_date, r.to_date, r.updated_at, r.error_code
                      FROM candle_backfill_run r JOIN symbols s USING (trading_symbol)
                     WHERE r.exchange = 'NSE' AND r.interval = 'ONE_DAY'
                       AND r.from_date <= ? AND r.to_date >= ?
                     ORDER BY r.trading_symbol, r.updated_at DESC, r.id DESC
                ), mapped AS (
                    SELECT DISTINCT i.trading_symbol
                      FROM instrument_master i JOIN symbols s USING (trading_symbol)
                     WHERE i.exchange = 'NSE' AND i.active = true
                )
                SELECT s.category, s.symbol, s.series, s.company_name, s.isin,
                       (m.trading_symbol IS NOT NULL) AS instrument_mapped,
                       coalesce(c.candle_count, 0) AS stored_candles,
                       c.first_date, c.last_date,
                       coalesce(rc.succeeded, 0) AS succeeded_attempts,
                       coalesce(rc.failed, 0) AS failed_attempts,
                       coalesce(rc.running, 0) AS running_attempts,
                       l.status AS latest_status, l.from_date AS latest_from_date,
                       l.to_date AS latest_through_date, l.updated_at AS latest_updated_at,
                       l.error_code AS latest_error_code
                  FROM symbols s
                  LEFT JOIN candles c USING (trading_symbol)
                  LEFT JOIN run_counts rc USING (trading_symbol)
                  LEFT JOIN latest l USING (trading_symbol)
                  LEFT JOIN mapped m USING (trading_symbol)
                 ORDER BY s.category, s.symbol, s.series
                """.formatted(values);

        List<Object> params = new ArrayList<>(targets.size() * 5 + 6);
        for (Target target : targets) {
            params.add(target.category());
            params.add(target.symbol());
            params.add(target.series());
            params.add(target.companyName());
            params.add(target.isin());
        }
        Instant from = request.fromDate().atStartOfDay(MARKET_ZONE).toInstant();
        Instant until = request.throughDate().plusDays(1).atStartOfDay(MARKET_ZONE).toInstant();
        params.add(from);
        params.add(until);
        params.add(request.throughDate());
        params.add(request.fromDate());
        params.add(request.throughDate());
        params.add(request.fromDate());

        List<Item> items = jdbc.query(sql, (rs, row) -> new Item(
                rs.getString("category"), rs.getString("symbol"), rs.getString("series"),
                rs.getString("company_name"), rs.getString("isin"), rs.getBoolean("instrument_mapped"),
                rs.getLong("stored_candles"), rs.getObject("first_date", LocalDate.class),
                rs.getObject("last_date", LocalDate.class), rs.getLong("succeeded_attempts"),
                rs.getLong("failed_attempts"), rs.getLong("running_attempts"),
                rs.getString("latest_status"), rs.getObject("latest_from_date", LocalDate.class),
                rs.getObject("latest_through_date", LocalDate.class),
                rs.getObject("latest_updated_at", java.time.OffsetDateTime.class) == null ? null
                        : rs.getObject("latest_updated_at", java.time.OffsetDateTime.class).toInstant(),
                rs.getString("latest_error_code")), params.toArray());

        int mapped = 0;
        int withCandles = 0;
        int withSuccessfulRuns = 0;
        long candlesStored = 0;
        long succeeded = 0;
        long failed = 0;
        long running = 0;
        for (Item item : items) {
            if (item.instrumentMapped()) mapped++;
            if (item.storedCandles() > 0) withCandles++;
            if (item.succeededAttempts() > 0) withSuccessfulRuns++;
            candlesStored += item.storedCandles();
            succeeded += item.succeededAttempts();
            failed += item.failedAttempts();
            running += item.runningAttempts();
        }
        int reits = request.snapshotId().equals("nifty-cap-2026-11-29") ? 3 : 0;
        int publishedRows = request.snapshotId().equals("nifty-cap-2026-11-29") ? 501 : targets.size();
        return new Response(Instant.now(), request.snapshotId(), request.fromDate(), request.throughDate(),
                targets.size(), mapped, withCandles, withSuccessfulRuns, candlesStored,
                succeeded, failed, running, publishedRows, reits, List.copyOf(items));
    }

    private static void validate(Request request) {
        if (request == null || request.snapshotId() == null || request.snapshotId().isBlank()
                || request.snapshotId().length() > 100 || request.fromDate() == null
                || request.throughDate() == null || request.fromDate().isAfter(request.throughDate())
                || java.time.temporal.ChronoUnit.DAYS.between(request.fromDate(), request.throughDate()) > 3_660
                || request.targets() == null || request.targets().isEmpty() || request.targets().size() > 600) {
            throw new MarketDataException("INVALID_INGESTION_PROGRESS_REQUEST",
                    "A bounded date range and between 1 and 600 universe targets are required");
        }
        if (!request.snapshotId().equals("nifty-cap-2026-11-29") || request.targets().size() != 498) {
            throw new MarketDataException("INVALID_INGESTION_PROGRESS_REQUEST",
                    "Only the audited 2026-11-29 Nifty cap stock snapshot is supported");
        }
        Set<String> identities = new HashSet<>();
        java.util.Map<String, Integer> categoryCounts = new java.util.HashMap<>();
        for (Target target : request.targets()) {
            if (target == null || target.category() == null || !CATEGORIES.contains(target.category())
                    || target.symbol() == null || !SYMBOL.matcher(target.symbol()).matches()
                    || target.series() == null || !Set.of("EQ", "BE").contains(target.series())
                    || target.companyName() == null || target.companyName().length() > 200
                    || target.isin() == null || !target.isin().matches("[A-Z0-9]{12}")
                    || !identities.add(target.symbol() + "-" + target.series())) {
                throw new MarketDataException("INVALID_INGESTION_PROGRESS_TARGET",
                        "Each target must be a unique NSE EQ or BE stock from a supported Nifty category");
            }
            categoryCounts.merge(target.category(), 1, Integer::sum);
        }
        if (categoryCounts.getOrDefault("NIFTY100", 0) != 100
                || categoryCounts.getOrDefault("NIFTYMIDCAP150", 0) != 149
                || categoryCounts.getOrDefault("NIFTYSMALLCAP250", 0) != 249) {
            throw new MarketDataException("INVALID_INGESTION_PROGRESS_REQUEST",
                    "Universe category totals do not match the audited official stock snapshot");
        }
    }
}
