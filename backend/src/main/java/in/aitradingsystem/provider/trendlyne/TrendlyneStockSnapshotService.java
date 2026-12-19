package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Cached, batched Trendlyne research evidence for Mind (scores, fundamentals, daily
 * technicals, broker consensus). Every provider attempt goes through the existing
 * durable quota gateway. Stored values are research context with their provider date;
 * they are never used as a trading price and never place an order.
 */
@Service
public class TrendlyneStockSnapshotService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TrendlyneStockSnapshotService.class);
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** Provider refreshes these daily; reuse a value for 20h before paying again. */
    static final Duration METRIC_TTL = Duration.ofHours(20);
    static final Duration BROKER_TTL = Duration.ofDays(7);
    static final Duration UNRESOLVED_TTL = Duration.ofDays(7);
    static final String DOMAIN = "stock_parameters";
    /** Not a provider metric: set when NSE lists the stock on the Emerge SME board. */
    public static final String SME_BOARD_FLAG = "nse_sme_board";

    private final JdbcTemplate jdbc;
    private final TrendlynePersonalQuotaGateway gateway;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    private final ReentrantLock refreshLock = new ReentrantLock();

    public TrendlyneStockSnapshotService(JdbcTemplate jdbc, TrendlynePersonalQuotaGateway gateway,
            GoldenSourceRightsRepository rights, Clock clock) {
        this.jdbc = jdbc; this.gateway = gateway; this.rights = rights; this.clock = clock;
    }

    public record Snapshot(String stockCode, Map<String, BigDecimal> metrics, LocalDate providerAsOf,
                           Instant acquiredAt, Broker broker, List<String> missingMetrics, boolean unresolved) {}
    public record Broker(BigDecimal avgTarget, BigDecimal avgUpsidePercent, BigDecimal aggRating,
                         Integer covering, Integer buy1y, Integer hold1y, Integer sell1y,
                         Instant providerUpdatedAt, String buySellZone, Instant acquiredAt) {}
    public record RefreshResult(String state, int requestedStocks, int reusedStocks, int callsAttempted,
                                int stocksUpdated, List<String> unresolved, List<String> skippedLabels) {}

    /** NSE trading symbol (e.g. INFY-EQ or INFY) to the Trendlyne NSE code. */
    public static String code(String tradingSymbol) {
        if (tradingSymbol == null) return null;
        String s = tradingSymbol.strip();
        if (s.endsWith("-EQ")) s = s.substring(0, s.length() - 3);
        return s.matches("[A-Za-z0-9_.&-]{1,64}") ? s : null;
    }

    public Map<String, Snapshot> snapshots(List<String> codes) {
        var out = new HashMap<String, Snapshot>();
        if (codes == null || codes.isEmpty()) return out;
        var wanted = codes.stream().filter(Objects::nonNull).distinct().limit(2000).toList();
        String in = String.join(",", java.util.Collections.nCopies(wanted.size(), "?"));
        var metrics = new HashMap<String, Map<String, BigDecimal>>();
        var asOf = new HashMap<String, LocalDate>();
        var acquired = new HashMap<String, Instant>();
        jdbc.query("SELECT stock_code,metric,value,provider_as_of,acquired_at FROM trendlyne_stock_metric WHERE stock_code IN (" + in + ")",
            rs -> {
                String c = rs.getString(1);
                metrics.computeIfAbsent(c, k -> new HashMap<>()).put(rs.getString(2), rs.getBigDecimal(3));
                LocalDate d = rs.getDate(4).toLocalDate();
                asOf.merge(c, d, (a, b) -> a.isBefore(b) ? a : b);
                Instant t = rs.getTimestamp(5).toInstant();
                // A point-in-time snapshot is not available until its newest constituent was acquired.
                acquired.merge(c, t, (a, b) -> a.isAfter(b) ? a : b);
            }, wanted.toArray());
        // NSE's own daily market-cap report is fresher than the provider value and costs no quota.
        // SME-board stocks (NSE Emerge, series SM/ST) are flagged so research can label them.
        jdbc.query("SELECT regexp_replace(trading_symbol,'-(EQ|SM|ST|BE)$',''), market_cap_inr/10000000, series "
                + "FROM market_cap_latest WHERE series IN ('EQ','BE','SM','ST') AND market_cap_inr>0 "
                + "AND regexp_replace(trading_symbol,'-(EQ|SM|ST|BE)$','') IN (" + in + ")",
            rs -> { var m = metrics.get(rs.getString(1));
                if (m == null) return;
                m.put("mcapq", rs.getBigDecimal(2).setScale(2, java.math.RoundingMode.HALF_UP));
                if ("SM".equals(rs.getString(3)) || "ST".equals(rs.getString(3))) m.put(SME_BOARD_FLAG, BigDecimal.ONE); },
            wanted.toArray());
        var brokers = new HashMap<String, Broker>();
        jdbc.query("SELECT stock_code,avg_target,avg_upside_percent,agg_rating,brokers_covering,buy_1y,hold_1y,sell_1y,"
                + "provider_updated_at,buy_sell_zone,acquired_at FROM trendlyne_stock_broker WHERE stock_code IN (" + in + ")",
            rs -> {
                var updated = rs.getTimestamp(9);
                brokers.put(rs.getString(1), new Broker(rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4),
                    (Integer) rs.getObject(5), (Integer) rs.getObject(6), (Integer) rs.getObject(7), (Integer) rs.getObject(8),
                    updated == null ? null : updated.toInstant(), rs.getString(10), rs.getTimestamp(11).toInstant()));
            }, wanted.toArray());
        var unresolved = new java.util.HashSet<String>(jdbc.queryForList(
            "SELECT stock_code FROM trendlyne_unresolved_code WHERE stock_code IN (" + in + ")", String.class, wanted.toArray()));
        for (String c : wanted) {
            var m = metrics.getOrDefault(c, Map.of());
            var missing = TrendlyneStockMetrics.TOKENS.stream().filter(t -> !m.containsKey(t)).toList();
            out.put(c, new Snapshot(c, Map.copyOf(m), asOf.get(c), acquired.get(c), brokers.get(c), missing,
                unresolved.contains(c)));
        }
        return out;
    }

    public TrendlyneResearchVerdict.Verdict verdict(TrendlyneResearchVerdict.Horizon horizon, Snapshot s) {
        LocalDate today = clock.instant().atZone(IST).toLocalDate();
        return TrendlyneResearchVerdict.evaluate(horizon, s == null ? Map.of() : s.metrics(),
            s == null ? null : s.providerAsOf(), today);
    }

    /**
     * Refreshes stale metrics for up to {@code maxCalls} batches of 10 stocks.
     * Fresh and recently-unresolved codes are reused, not re-requested. A batch that
     * fails with explicit unresolved codes (1012) records them and retries once without
     * them, still within {@code maxCalls}.
     */
    public RefreshResult refreshMetrics(List<String> codes, int maxCalls) {
        if (codes == null || maxCalls < 1) return new RefreshResult("NOTHING_TO_DO", 0, 0, 0, 0, List.of(), List.of());
        if (!permitted()) return new RefreshResult("SOURCE_USE_UNVERIFIED", codes.size(), 0, 0, 0, List.of(), List.of());
        if (!refreshLock.tryLock()) return new RefreshResult("IN_PROGRESS", codes.size(), 0, 0, 0, List.of(), List.of());
        try {
            Instant now = clock.instant();
            var unique = new LinkedHashSet<String>();
            for (String c : codes) if (c != null && c.matches("[A-Za-z0-9_.&-]{1,64}")) unique.add(c);
            var stale = staleCodes(List.copyOf(unique), now);
            int reused = unique.size() - stale.size();
            int calls = 0, updated = 0;
            var unresolved = new ArrayList<String>();
            var skipped = new LinkedHashSet<String>();
            String state = stale.isEmpty() ? "ALL_FRESH" : "OK";
            var queue = new ArrayList<>(stale);
            while (!queue.isEmpty() && calls < maxCalls) {
                var batch = new ArrayList<>(queue.subList(0, Math.min(TrendlyneRequestPlanner.STOCKS_PER_CALL, queue.size())));
                queue.subList(0, batch.size()).clear();
                calls++;
                var outcome = gateway.execute(TrendlyneToolRequest.stockValues(batch, TrendlyneStockMetrics.TOKENS));
                if (outcome.state() != TrendlynePersonalQuotaGateway.State.RECEIVED) {
                    state = outcome.state().name();
                    if (outcome.state() == TrendlynePersonalQuotaGateway.State.QUOTA_EXHAUSTED
                            || outcome.state() == TrendlynePersonalQuotaGateway.State.DISABLED
                            || outcome.state() == TrendlynePersonalQuotaGateway.State.NO_ALLOCATION) break;
                    continue;
                }
                var parsed = TrendlyneStockMetrics.parse(TrendlyneStockMetrics.providerPayload(outcome.data()), batch);
                if (parsed.status() == TrendlyneStockMetrics.Status.UNRESOLVED_CODES) {
                    for (String bad : parsed.unresolvedCodes()) {
                        jdbc.update("INSERT INTO trendlyne_unresolved_code(stock_code,observed_at) VALUES (?,?) "
                            + "ON CONFLICT (stock_code) DO UPDATE SET observed_at=EXCLUDED.observed_at", bad, Timestamp.from(now));
                        unresolved.add(bad);
                    }
                    batch.removeAll(parsed.unresolvedCodes());
                    if (!batch.isEmpty()) queue.addAll(0, batch); // retried once in the next call
                    continue;
                }
                if (parsed.status() != TrendlyneStockMetrics.Status.OK) { state = "RESPONSE_" + parsed.status(); continue; }
                skipped.addAll(parsed.skippedLabels());
                Instant acquired = clock.instant();
                var touched = new java.util.HashSet<String>();
                for (var m : parsed.metrics()) {
                    jdbc.update("""
                        INSERT INTO trendlyne_stock_metric(stock_code,metric,value,provider_as_of,acquired_at)
                        VALUES (?,?,?,?,?)
                        ON CONFLICT (stock_code,metric) DO UPDATE SET value=EXCLUDED.value,
                            provider_as_of=EXCLUDED.provider_as_of, acquired_at=EXCLUDED.acquired_at
                        """, m.stockCode(), m.metric(), m.value(), java.sql.Date.valueOf(m.providerAsOf()),
                        Timestamp.from(acquired));
                    touched.add(m.stockCode());
                }
                for (String c : touched) jdbc.update("DELETE FROM trendlyne_unresolved_code WHERE stock_code=?", c);
                updated += touched.size();
            }
            if (!queue.isEmpty() && "OK".equals(state)) state = "DEFERRED_BY_CALL_BUDGET";
            LOG.info("Trendlyne snapshot refresh state={} requested={} reused={} calls={} updated={} unresolved={}",
                state, unique.size(), reused, calls, updated, unresolved.size());
            return new RefreshResult(state, unique.size(), reused, calls, updated, List.copyOf(unresolved), List.copyOf(skipped));
        } finally { refreshLock.unlock(); }
    }

    /** One OVERVIEW call for broker consensus and buy/sell zone; reused for 7 days. */
    public String refreshBroker(String code) {
        if (code == null || !code.matches("[A-Za-z0-9_.&-]{1,64}")) return "INVALID_REQUEST";
        if (!permitted()) return "SOURCE_USE_UNVERIFIED";
        Instant now = clock.instant();
        var fresh = jdbc.queryForObject("SELECT count(*) FROM trendlyne_stock_broker WHERE stock_code=? AND acquired_at>?",
            Integer.class, code, Timestamp.from(now.minus(BROKER_TTL)));
        if (fresh != null && fresh > 0) return "FRESH";
        var outcome = gateway.execute(TrendlyneToolRequest.overview(code, TrendlyneToolRequest.OverviewView.OVERVIEW));
        if (outcome.state() != TrendlynePersonalQuotaGateway.State.RECEIVED) return outcome.state().name();
        var payload = TrendlyneStockMetrics.providerPayload(outcome.data());
        if (payload == null || !payload.isTextual()) return "RESPONSE_UNVERIFIED";
        var b = TrendlyneStockMetrics.broker(payload.asText());
        if (b == null) return "NO_BROKER_DATA";
        jdbc.update("""
            INSERT INTO trendlyne_stock_broker(stock_code,avg_target,avg_upside_percent,agg_rating,brokers_covering,
                buy_1y,hold_1y,sell_1y,provider_updated_at,buy_sell_zone,acquired_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT (stock_code) DO UPDATE SET avg_target=EXCLUDED.avg_target,
                avg_upside_percent=EXCLUDED.avg_upside_percent, agg_rating=EXCLUDED.agg_rating,
                brokers_covering=EXCLUDED.brokers_covering, buy_1y=EXCLUDED.buy_1y, hold_1y=EXCLUDED.hold_1y,
                sell_1y=EXCLUDED.sell_1y, provider_updated_at=EXCLUDED.provider_updated_at,
                buy_sell_zone=EXCLUDED.buy_sell_zone, acquired_at=EXCLUDED.acquired_at
            """, code, b.avgTarget(), b.avgUpsidePercent(), b.aggRating(), b.covering(), b.buy1y(), b.hold1y(),
            b.sell1y(), b.providerUpdatedAt() == null ? null : Timestamp.from(b.providerUpdatedAt().toInstant()),
            b.buySellZone(), Timestamp.from(clock.instant()));
        return "UPDATED";
    }

    List<String> staleCodes(List<String> codes, Instant now) {
        if (codes.isEmpty()) return List.of();
        String in = String.join(",", java.util.Collections.nCopies(codes.size(), "?"));
        var params = new ArrayList<Object>();
        params.add(Timestamp.from(now.minus(METRIC_TTL)));
        params.addAll(codes);
        var fresh = new java.util.HashSet<String>(jdbc.queryForList(
            "SELECT stock_code FROM trendlyne_stock_metric WHERE acquired_at>? AND stock_code IN (" + in + ") "
                + "GROUP BY stock_code HAVING count(*)>=5", String.class, params.toArray()));
        params.set(0, Timestamp.from(now.minus(UNRESOLVED_TTL)));
        fresh.addAll(jdbc.queryForList("SELECT stock_code FROM trendlyne_unresolved_code WHERE observed_at>? AND stock_code IN ("
            + in + ")", String.class, params.toArray()));
        return codes.stream().filter(c -> !fresh.contains(c)).toList();
    }

    boolean permitted() {
        Instant now = clock.instant();
        return rights.isPermitted("TRENDLYNE", DOMAIN, GoldenSourceRightsRepository.Use.RAW_RETENTION, now)
            && rights.isPermitted("TRENDLYNE", DOMAIN, GoldenSourceRightsRepository.Use.MODEL_INFERENCE, now);
    }
}
