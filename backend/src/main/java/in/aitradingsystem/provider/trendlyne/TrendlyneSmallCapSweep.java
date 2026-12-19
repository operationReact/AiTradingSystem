package in.aitradingsystem.provider.trendlyne;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Builds Trendlyne fundamentals coverage for the multibagger universe: listed NSE equities
 * whose market cap in NSE's daily report is at most ₹5,000 Cr (micro and nano caps), on the
 * main board and on the NSE Emerge SME board.
 * Large caps are never requested, so no quota is spent on stocks that cannot qualify.
 * Never-fetched stocks go first, then stocks whose fundamentals are older than 14 days.
 * Research only: nothing here places an order.
 */
@Service
public class TrendlyneSmallCapSweep {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TrendlyneSmallCapSweep.class);
    static final Duration REFRESH_AFTER = Duration.ofDays(14);
    /** Before this deploy the 1Y revenue growth label was not parsed; those stocks are re-requested once. */
    static final java.time.Instant ONE_YEAR_GROWTH_PARSED_FROM = java.time.Instant.parse("2026-12-19T10:10:00Z");
    /** NSE main board (EQ, BE) and NSE Emerge SME board (SM, ST); report symbols carry -SM/-ST/-BE. */
    static final String CODE_SQL = "regexp_replace(c.trading_symbol,'-(EQ|SM|ST|BE)$','')";
    static final String UNIVERSE_SQL = """
        SELECT regexp_replace(c.trading_symbol,'-(EQ|SM|ST|BE)$','') AS trading_symbol FROM market_cap_latest c
        WHERE c.series IN ('EQ','BE','SM','ST') AND upper(c.category)='LISTED' AND c.market_cap_inr>0
          AND c.market_cap_inr<=50000000000 AND c.last_trade_date>=c.report_date-7
          AND upper(c.security_name) !~ '(ETF|MUTUAL FUND|REIT|INVIT|EXCHANGE TRADED FUND|INDEX FUND)'
        """;

    private final JdbcTemplate jdbc;
    private final TrendlyneStockSnapshotService snapshots;
    private final Clock clock;
    private final boolean enabled;
    private final int dailyCalls;

    public TrendlyneSmallCapSweep(JdbcTemplate jdbc, TrendlyneStockSnapshotService snapshots, Clock clock,
            @Value("${app.trendlyne.smallcap-sweep.enabled:true}") boolean enabled,
            @Value("${app.trendlyne.smallcap-sweep.daily-calls:30}") int dailyCalls) {
        this.jdbc = jdbc; this.snapshots = snapshots; this.clock = clock;
        this.enabled = enabled; this.dailyCalls = Math.max(0, Math.min(dailyCalls, 40));
    }

    public record Coverage(int universe, int withFundamentals, int nano, int micro, int sme, int dueForRefresh) {}

    public Coverage coverage() {
        var row = jdbc.queryForMap("""
            WITH u AS (""" + UNIVERSE_SQL.replace("AS trading_symbol FROM", "AS trading_symbol, c.market_cap_inr, c.series FROM") + """
            ), f AS (SELECT stock_code, max(acquired_at) a FROM trendlyne_stock_metric
                     WHERE metric IN ('roeaave3','rev3a') GROUP BY stock_code)
            SELECT count(*) universe, count(f.stock_code) covered,
                   count(*) FILTER (WHERE u.market_cap_inr<5000000000) nano,
                   count(*) FILTER (WHERE u.market_cap_inr>=5000000000) micro,
                   count(*) FILTER (WHERE u.series IN ('SM','ST')) sme,
                   count(*) FILTER (WHERE f.stock_code IS NULL OR f.a<?) due
            FROM u LEFT JOIN f ON f.stock_code=u.trading_symbol
            """, Timestamp.from(clock.instant().minus(REFRESH_AFTER)));
        return new Coverage(((Number) row.get("universe")).intValue(), ((Number) row.get("covered")).intValue(),
            ((Number) row.get("nano")).intValue(), ((Number) row.get("micro")).intValue(),
            ((Number) row.get("sme")).intValue(),
            ((Number) row.get("due")).intValue());
    }

    /** Stocks to request next, never-fetched first; unresolved codes are skipped for a week. */
    List<String> queue(int limit) {
        return jdbc.queryForList("WITH u AS (" + UNIVERSE_SQL + """
            ), f AS (SELECT stock_code, max(acquired_at) a FROM trendlyne_stock_metric
                     WHERE metric IN ('roeaave3','rev3a') GROUP BY stock_code)
            SELECT u.trading_symbol FROM u LEFT JOIN f ON f.stock_code=u.trading_symbol
            WHERE (f.stock_code IS NULL OR f.a<? OR (f.a<? AND NOT EXISTS (SELECT 1 FROM trendlyne_stock_metric y
                     WHERE y.stock_code=u.trading_symbol AND y.metric='rev1a')))
              AND NOT EXISTS (SELECT 1 FROM trendlyne_unresolved_code x
                              WHERE x.stock_code=u.trading_symbol AND x.observed_at>?)
            ORDER BY f.a NULLS FIRST, md5(u.trading_symbol) LIMIT ?
            """, String.class, Timestamp.from(clock.instant().minus(REFRESH_AFTER)),
            Timestamp.from(ONE_YEAR_GROWTH_PARSED_FROM),
            Timestamp.from(clock.instant().minus(TrendlyneStockSnapshotService.UNRESOLVED_TTL)), limit);
    }

    public TrendlyneStockSnapshotService.RefreshResult sweep(int calls) {
        int budget = Math.max(0, Math.min(calls, 40));
        var codes = queue(budget * TrendlyneRequestPlanner.STOCKS_PER_CALL);
        var result = snapshots.refreshMetrics(codes, budget);
        LOG.info("Trendlyne small-cap sweep state={} queued={} calls={} updated={}", result.state(), codes.size(),
            result.callsAttempted(), result.stocksUpdated());
        return result;
    }

    /** Evening run, after the trading-day jobs, so it only uses quota they left. */
    @Scheduled(cron = "0 10 19 * * *", zone = "Asia/Kolkata")
    public void scheduledSweep() {
        if (!enabled || dailyCalls < 1) return;
        try { sweep(dailyCalls); } catch (RuntimeException e) { LOG.warn("Trendlyne small-cap sweep failed: {}", e.toString()); }
    }
}
