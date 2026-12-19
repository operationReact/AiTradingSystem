package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Effect;
import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Horizon;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Wires stored Trendlyne evidence into Mind research flows: swing/positional screening,
 * multibagger research, intraday context and stock detail. Reads are local (no quota);
 * refreshes are batched (10 stocks per call) and capped per run.
 */
@Service
public class TrendlyneMindResearchFlows {
    private final JdbcTemplate jdbc;
    private final TrendlyneStockSnapshotService snapshots;
    private final Clock clock;
    private final boolean enabled;
    private final int preMarketCalls, midDayCalls;

    private org.springframework.beans.factory.ObjectProvider<TrendlyneSmallCapSweep> sweep;

    @org.springframework.beans.factory.annotation.Autowired
    void setSweep(org.springframework.beans.factory.ObjectProvider<TrendlyneSmallCapSweep> sweep) { this.sweep = sweep; }

    public TrendlyneMindResearchFlows(JdbcTemplate jdbc, TrendlyneStockSnapshotService snapshots, Clock clock,
            @Value("${app.trendlyne.mind-research.enabled:true}") boolean enabled,
            @Value("${app.trendlyne.mind-research.pre-market-calls:10}") int preMarketCalls,
            @Value("${app.trendlyne.mind-research.mid-day-calls:3}") int midDayCalls) {
        this.jdbc = jdbc; this.snapshots = snapshots; this.clock = clock; this.enabled = enabled;
        this.preMarketCalls = Math.max(0, Math.min(preMarketCalls, 30));
        this.midDayCalls = Math.max(0, Math.min(midDayCalls, 10));
    }

    public record Evidence(TrendlyneStockSnapshotService.Snapshot snapshot,
                           Map<Horizon, TrendlyneResearchVerdict.Verdict> verdicts) {}
    public record SwingRow(long instrumentId, String symbol, String stockCode, List<String> strategies,
                           TrendlyneResearchVerdict.Verdict swing, TrendlyneResearchVerdict.Verdict positional,
                           String effectOnRanking, Integer originalRank, int rank) {}
    public record SwingView(String source, UUID scanRunId, Instant scanStartedAt, int candidates, int withEvidence,
                            int demoted, int promoted, List<SwingRow> rows) {}
    public record MultibaggerRow(String stockCode, TrendlyneResearchVerdict.Verdict verdict, BigDecimal roe3y,
                                 BigDecimal debtToEquity, BigDecimal piotroski, BigDecimal durability,
                                 BigDecimal marketCapCr, String sizeClass, BigDecimal revenueGrowth3y,
                                 BigDecimal profitGrowth3y, String board) {}
    public record MultibaggerView(String source, int stocksWithEvidence, int supports, int neutral, int caution,
                                  List<MultibaggerRow> rows, String sizeRule, int largerCapsExcluded,
                                  int sizeUnknown, TrendlyneSmallCapSweep.Coverage universe) {}

    public Evidence evidence(String code) {
        var s = snapshots.snapshots(List.of(code)).get(code);
        var verdicts = new LinkedHashMap<Horizon, TrendlyneResearchVerdict.Verdict>();
        for (Horizon h : Horizon.values()) verdicts.put(h, snapshots.verdict(h, s));
        return new Evidence(s, verdicts);
    }

    /** Intraday context for one symbol: local read only, never a provider call on the trade path. */
    public TrendlyneResearchVerdict.Verdict intraday(String tradingSymbol) {
        String code = TrendlyneStockSnapshotService.code(tradingSymbol);
        if (code == null) return TrendlyneResearchVerdict.evaluate(Horizon.INTRADAY, Map.of(), null, null);
        return snapshots.verdict(Horizon.INTRADAY, snapshots.snapshots(List.of(code)).get(code));
    }

    /** Latest daily swing scan candidates re-ranked by Trendlyne evidence (CAUTION is demoted, never removed). */
    public SwingView swing() {
        var run = jdbc.query("""
            SELECT r.id, r.started_at FROM research_scan_run r
            WHERE r.interval='ONE_DAY' AND r.status <> 'FAILED' AND r.status <> 'RUNNING'
              AND EXISTS (SELECT 1 FROM research_scan_outcome o WHERE o.scan_run_id=r.id AND o.outcome='CANDIDATE')
            ORDER BY r.started_at DESC LIMIT 1
            """, (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant()});
        if (run.isEmpty()) return new SwingView("TRENDLYNE_STORED", null, null, 0, 0, 0, 0, List.of());
        UUID id = (UUID) run.getFirst()[0];
        var strategies = new LinkedHashMap<Long, List<String>>();
        var symbols = new LinkedHashMap<Long, String>();
        jdbc.query("""
            SELECT o.instrument_id, i.trading_symbol, o.strategy FROM research_scan_outcome o
            JOIN instrument_master i ON i.instrument_id=o.instrument_id
            WHERE o.scan_run_id=? AND o.outcome='CANDIDATE' ORDER BY o.instrument_id, o.strategy
            """, rs -> {
                long iid = rs.getLong(1);
                symbols.putIfAbsent(iid, rs.getString(2));
                strategies.computeIfAbsent(iid, k -> new ArrayList<>()).add(rs.getString(3));
            }, id);
        var codes = new LinkedHashMap<Long, String>();
        symbols.forEach((k, v) -> { var c = TrendlyneStockSnapshotService.code(v); if (c != null) codes.put(k, c); });
        var snaps = snapshots.snapshots(List.copyOf(new LinkedHashSet<>(codes.values())));
        var rows = new ArrayList<SwingRow>();
        int original = 0;
        for (var e : symbols.entrySet()) {
            original++;
            String code = codes.get(e.getKey());
            var snap = code == null ? null : snaps.get(code);
            rows.add(new SwingRow(e.getKey(), e.getValue(), code, List.copyOf(strategies.get(e.getKey())),
                snapshots.verdict(Horizon.SWING, snap), snapshots.verdict(Horizon.POSITIONAL, snap),
                null, original, 0));
        }
        // Stable re-rank: SUPPORTS > NEUTRAL > MISSING > CAUTION; ties keep scanner order.
        var order = Map.of(Effect.SUPPORTS, 0, Effect.NEUTRAL, 1, Effect.MISSING, 2, Effect.CAUTION, 3);
        rows.sort(Comparator.comparing((SwingRow r) -> order.get(r.swing().effect())).thenComparing(SwingRow::originalRank));
        var ranked = new ArrayList<SwingRow>();
        int demoted = 0, promoted = 0, withEvidence = 0;
        for (int i = 0; i < rows.size(); i++) {
            var r = rows.get(i);
            String effect = switch (r.swing().effect()) {
                case SUPPORTS -> "PROMOTED";
                case CAUTION -> "DEMOTED";
                case MISSING -> "UNCHANGED_NO_EVIDENCE";
                case NEUTRAL -> "UNCHANGED";
            };
            if (r.swing().effect() == Effect.CAUTION) demoted++;
            if (r.swing().effect() == Effect.SUPPORTS) promoted++;
            if (r.swing().effect() != Effect.MISSING) withEvidence++;
            ranked.add(new SwingRow(r.instrumentId(), r.symbol(), r.stockCode(), r.strategies(), r.swing(),
                r.positional(), effect, r.originalRank(), i + 1));
        }
        return new SwingView("TRENDLYNE_STORED", id, (Instant) run.getFirst()[1], ranked.size(), withEvidence,
            demoted, promoted, List.copyOf(ranked));
    }

    /**
     * Multibagger research limited to micro and nano caps (market cap ≤ ₹5,000 Cr, NSE's daily
     * report first, provider value otherwise). Larger companies are excluded and counted;
     * a stock whose size is unknown is not treated as small.
     */
    public MultibaggerView multibagger(int limit) {
        var codes = jdbc.queryForList("SELECT DISTINCT stock_code FROM trendlyne_stock_metric ORDER BY stock_code LIMIT 2000",
            String.class);
        var snaps = snapshots.snapshots(codes);
        var rows = new ArrayList<MultibaggerRow>();
        int s = 0, n = 0, c = 0, large = 0, unknown = 0;
        for (String code : codes) {
            var snap = snaps.get(code);
            var m = snap == null ? Map.<String,BigDecimal>of() : snap.metrics();
            BigDecimal mcap = m.get("mcapq");
            if (mcap == null) { unknown++; continue; }
            if (mcap.compareTo(TrendlyneResearchVerdict.MULTIBAGGER_MAX_MCAP_CR) > 0) { large++; continue; }
            var v = snapshots.verdict(Horizon.MULTIBAGGER, snap);
            if (v.effect() == Effect.SUPPORTS) s++;
            else if (v.effect() == Effect.NEUTRAL) n++;
            else if (v.effect() == Effect.CAUTION) c++;
            rows.add(new MultibaggerRow(code, v, m.get("roeaave3"), m.get("debtcea"), m.get("pitroskif"),
                m.get("tldurabilitymetric"), mcap, TrendlyneResearchVerdict.sizeClass(mcap), m.get("rev3a"), m.get("ni3a"),
                m.containsKey(TrendlyneStockSnapshotService.SME_BOARD_FLAG) ? "NSE_SME" : "MAIN"));
        }
        var order = Map.of(Effect.SUPPORTS, 0, Effect.NEUTRAL, 1, Effect.CAUTION, 2, Effect.MISSING, 3);
        rows.sort(Comparator.comparing((MultibaggerRow r) -> order.get(r.verdict().effect()))
            .thenComparing(r -> r.profitGrowth3y() == null ? BigDecimal.valueOf(-1e9) : r.profitGrowth3y(), Comparator.reverseOrder()));
        TrendlyneSmallCapSweep.Coverage coverage = null;
        var sw = sweep == null ? null : sweep.getIfAvailable();
        if (sw != null) try { coverage = sw.coverage(); } catch (RuntimeException ignored) { }
        return new MultibaggerView("TRENDLYNE_STORED+NSE_MARKET_CAP", rows.size(), s, n, c,
            List.copyOf(rows.subList(0, Math.min(Math.max(1, limit), rows.size()))),
            "Micro and nano caps only (main board and NSE Emerge SME): market cap at most ₹5,000 Cr", large, unknown, coverage);
    }

    public record TradeEffect(String symbol, String strategy, String effect, String reasons,
                              java.time.LocalDate trendlyneAsOf, Instant enteredAt, boolean closed, BigDecimal netInr) {}
    public record EffectSummary(String effect, int trades, int closed, BigDecimal netInr) {}
    public record TradeEffects(List<EffectSummary> summary, List<TradeEffect> trades) {}

    /** Measured outcome of automatic PAPER entries grouped by the recorded Trendlyne effect. */
    public TradeEffects tradeEffects(int limit) {
        var trades = jdbc.query("""
            SELECT s.trading_symbol, s.strategy_id, COALESCE(t.trendlyne_effect,'NOT_RECORDED'), t.trendlyne_reasons,
                   t.trendlyne_as_of, t.entry_at, t.exit_order_id IS NOT NULL,
                   CASE WHEN x.id IS NULL THEN NULL
                        ELSE (x.fill_price-e.fill_price)*t.quantity - (e.fees_paise+x.fees_paise)/100.0 END
            FROM mind_live_paper_trade t
            JOIN mind_live_research_signal s ON s.signal_id=t.signal_id
            JOIN customer_paper_manual_order e ON e.id=t.entry_order_id
            LEFT JOIN customer_paper_manual_order x ON x.id=t.exit_order_id
            ORDER BY t.entry_at DESC LIMIT ?
            """, (rs, n) -> new TradeEffect(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getDate(5) == null ? null : rs.getDate(5).toLocalDate(), rs.getTimestamp(6).toInstant(),
                rs.getBoolean(7), rs.getBigDecimal(8)), Math.min(Math.max(limit, 1), 500));
        var groups = new LinkedHashMap<String, EffectSummary>();
        for (var t : trades) {
            var g = groups.getOrDefault(t.effect(), new EffectSummary(t.effect(), 0, 0, BigDecimal.ZERO));
            groups.put(t.effect(), new EffectSummary(t.effect(), g.trades() + 1, g.closed() + (t.closed() ? 1 : 0),
                t.netInr() == null ? g.netInr() : g.netInr().add(t.netInr())));
        }
        return new TradeEffects(List.copyOf(groups.values()), trades);
    }

    public record HoldingRow(String roomName, String roomFocus, String symbol, String stockCode, long quantity,
                             BigDecimal avgCostInr, TrendlyneResearchVerdict.Verdict verdict,
                             TrendlyneStockSnapshotService.Snapshot snapshot) {}
    public record PortfolioView(String source, int holdings, int withEvidence, int supports, int caution,
                                List<HoldingRow> rows) {}

    /** Open PAPER holdings of the owner with Trendlyne evidence judged for each room's horizon. */
    public PortfolioView portfolio() {
        var raw = jdbc.query("""
            SELECT r.name, r.focus, i.trading_symbol, SUM(p.quantity)::bigint,
                   SUM(p.avg_cost_paise::numeric*p.quantity)/NULLIF(SUM(p.quantity),0)/100
            FROM customer_paper_manual_position p
            JOIN customer_trading_room r ON r.id=p.room_id AND r.user_id=p.user_id AND r.mode='PAPER'
            JOIN instrument_master i ON i.instrument_id=p.instrument_id
            WHERE p.quantity>0
            GROUP BY r.name, r.focus, i.trading_symbol ORDER BY r.name, i.trading_symbol LIMIT 500
            """, (rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getBigDecimal(5)});
        var codes = new LinkedHashSet<String>();
        for (var r : raw) { var c = TrendlyneStockSnapshotService.code((String) r[2]); if (c != null) codes.add(c); }
        var snaps = snapshots.snapshots(List.copyOf(codes));
        var rows = new ArrayList<HoldingRow>();
        int with = 0, sup = 0, cau = 0;
        for (var r : raw) {
            String focus = (String) r[1];
            Horizon h = switch (focus == null ? "" : focus) {
                case "INTRADAY" -> Horizon.INTRADAY;
                case "LONG_TERM" -> Horizon.POSITIONAL;
                default -> Horizon.SWING;
            };
            String code = TrendlyneStockSnapshotService.code((String) r[2]);
            var snap = code == null ? null : snaps.get(code);
            var v = snapshots.verdict(h, snap);
            if (v.effect() != Effect.MISSING) with++;
            if (v.effect() == Effect.SUPPORTS) sup++;
            if (v.effect() == Effect.CAUTION) cau++;
            rows.add(new HoldingRow((String) r[0], focus, (String) r[2], code, (Long) r[3], (BigDecimal) r[4], v, snap));
        }
        return new PortfolioView("TRENDLYNE_STORED", rows.size(), with, sup, cau, List.copyOf(rows));
    }

    /** Pre-market: research candidates and recent market observations. */
    @Scheduled(cron = "0 40 8 * * MON-FRI", zone = "Asia/Kolkata")
    public void preMarketRefresh() {
        if (enabled) refresh(preMarketCalls, true);
    }

    /** Mid-day: symbols Mind signalled today that still lack evidence. */
    @Scheduled(cron = "0 40 12 * * MON-FRI", zone = "Asia/Kolkata")
    public void midDayRefresh() {
        if (enabled) refresh(midDayCalls, false);
    }

    public TrendlyneStockSnapshotService.RefreshResult refresh(int maxCalls, boolean includeSwing) {
        var codes = new LinkedHashSet<String>();
        // Research priorities do not depend on account holdings.
        if (includeSwing) for (var r : swing().rows()) if (r.stockCode() != null) codes.add(r.stockCode());
        jdbc.queryForList("""
            SELECT DISTINCT trading_symbol FROM mind_live_research_signal
            WHERE evaluated_at > now() - interval '4 days' ORDER BY trading_symbol LIMIT 500
            """, String.class).forEach(s -> { var c = TrendlyneStockSnapshotService.code(s); if (c != null) codes.add(c); });
        return snapshots.refreshMetrics(List.copyOf(codes), maxCalls);
    }
}
