package in.aitradingsystem.api;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owner read model that turns raw per-strategy observations into one ranked idea per stock and engine.
 * Strategies that agree on the same stock are grouped; "no signal" and blocked rows are left out.
 * Research only: nothing here places or authorizes an order.
 */
@Service
public class MindIdeasReadService {
    static final int WINDOW_DAYS = 7;
    static final int MAX_IDEAS = 60;

    public record StrategyRef(String code, String name, String plain) {}
    public record Trendlyne(String effect, String reason) {}
    public record Plan(BigDecimal entry, BigDecimal stop, BigDecimal target) {}
    public record Idea(String engine, String symbol, String direction, int score, String status, String headline,
                       List<StrategyRef> strategies, Instant evaluatedAt, Instant expiresAt, BigDecimal price,
                       String priceLabel, Plan plan, Trendlyne trendlyne, String next) {}
    public record EngineSummary(String engine, int activeStocks, int expiredStocks, int signals, Instant latestAt,
                                int preparedStocks) {
        public EngineSummary(String engine, int activeStocks, int expiredStocks, int signals, Instant latestAt) {
            this(engine, activeStocks, expiredStocks, signals, latestAt, 0);
        }
    }
    public record Ideas(String contractVersion, boolean readOnly, Instant asOf, String engine, int totalStocks,
                        List<Idea> ideas, List<EngineSummary> engines) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectProvider<in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows> flows;
    private ObjectProvider<in.aitradingsystem.marketdata.MarketSessionCalendar> calendar;
    @org.springframework.beans.factory.annotation.Autowired
    void setCalendar(ObjectProvider<in.aitradingsystem.marketdata.MarketSessionCalendar> calendar) { this.calendar = calendar; }

    public MindIdeasReadService(JdbcTemplate jdbc, Clock clock,
            ObjectProvider<in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows> flows) {
        this.jdbc = jdbc; this.clock = clock; this.flows = flows;
    }

    private record Obs(String engine, String symbol, String strategy, String signal, Instant evaluatedAt, Instant expiresAt) {}

    private static Instant time(java.sql.ResultSet r, int c) throws java.sql.SQLException {
        var t = r.getTimestamp(c); return t == null ? null : t.toInstant();
    }

    /** Score 0-99: agreement first, then Trendlyne, then freshness. Shown so ideas can be ranked, not as a probability. */
    static int score(int strategies, String trendlyne, boolean expired) {
        int s = 38 + 12 * Math.min(strategies, 4);
        if ("SUPPORTS".equals(trendlyne)) s += 10;
        else if ("CAUTION".equals(trendlyne)) s -= 15;
        if (expired) s -= 20;
        return Math.max(1, Math.min(99, s));
    }

    static String status(String engine, int score, boolean expired) {
        if (expired) return "EXPIRED";
        return score >= 62 ? "READY" : "WATCHING";
    }

    static String next(String engine, String status) {
        boolean intraday = engine.endsWith("_INTRADAY");
        return switch (status) {
            case "EXPIRED" -> intraday ? "Expired at the session close. Mind looks for it again next session."
                                       : "This setup is older than its valid window. Mind needs a fresh signal.";
            case "READY" -> intraday ? "Live setup: Mind can open a paper trade now, and closes it by 15:20."
                    : engine.startsWith("OPTIONS_") ? "Paper only: Mind needs fresh option quotes before a paper trade."
                    : "At the next market open Mind checks the live price before any paper trade.";
            default -> "Watching: Mind waits for another strategy to agree or for price confirmation.";
        };
    }

    static String headline(List<StrategyRef> strategies, String direction) {
        String dir = direction != null && direction.contains("SHORT") ? "a fall" : "an upmove";
        if (strategies.size() == 1) return strategies.getFirst().name() + " signal";
        return strategies.size() + " strategies agree on " + dir;
    }

    @Transactional(readOnly = true, timeout = 20)
    public Ideas read(String engine, int limit) {
        Instant now = clock.instant(), start = now.minusSeconds(WINDOW_DAYS * 86400L);
        boolean all = engine == null || engine.isBlank() || "ALL".equals(engine);
        int cap = Math.max(1, Math.min(limit, MAX_IDEAS));
        List<Idea> ideas = new ArrayList<>();
        List<EngineSummary> summaries = new ArrayList<>();
        int total = 0;

        // Latest status per stock and strategy; a newer no-signal or blocked row hides an older candidate.
        var rows = jdbc.query("""
            SELECT engine,symbol,strategy,signal,evaluated_at,expires_at FROM (
              SELECT DISTINCT ON(engine,symbol,strategy) engine,symbol,strategy,signal,status,evaluated_at,expires_at
              FROM mind_analysis_observations WHERE evaluated_at>=? AND evaluated_at<=?
              AND engine LIKE ANY (ARRAY['EQUITY_%','OPTIONS_%','FUTURES_%'])
              ORDER BY engine,symbol,strategy,evaluated_at DESC,
                CASE status WHEN 'BLOCKED' THEN 0 WHEN 'NO_TRADE' THEN 1 ELSE 2 END) latest
            WHERE status='RESEARCH_CANDIDATE'
            """, (r, n) -> new Obs(r.getString(1), r.getString(2), r.getString(3), r.getString(4), time(r, 5), time(r, 6)),
            Timestamp.from(start), Timestamp.from(now));

        Map<String, Map<String, List<Obs>>> byEngine = new TreeMap<>();
        for (var o : rows) byEngine.computeIfAbsent(o.engine(), k -> new LinkedHashMap<>())
            .computeIfAbsent(o.symbol(), k -> new ArrayList<>()).add(o);

        var effects = trendlyneEffects(now, start);
        for (var e : byEngine.entrySet()) {
            int active = 0, expired = 0, signals = 0; Instant latest = null;
            List<Idea> engineIdeas = new ArrayList<>();
            for (var s : e.getValue().entrySet()) {
                var list = s.getValue();
                signals += list.size();
                Instant newest = list.stream().map(Obs::evaluatedAt).max(Comparator.naturalOrder()).orElse(null);
                if (latest == null || (newest != null && newest.isAfter(latest))) latest = newest;
                boolean isExpired = isExpired(e.getKey(), list, now);
                if (isExpired) expired++; else active++;
                var refs = list.stream().map(o -> {
                    var g = MindStrategyGlossary.of(o.strategy());
                    return new StrategyRef(g.code(), g.name(), g.plain());
                }).distinct().toList();
                var tl = effects.get(e.getKey() + "|" + s.getKey());
                int sc = score(refs.size(), tl == null ? null : tl.effect(), isExpired);
                String st = status(e.getKey(), sc, isExpired);
                var first = list.getFirst();
                Instant expiresAt = list.stream().map(Obs::expiresAt).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
                engineIdeas.add(new Idea(e.getKey(), s.getKey(), first.signal(), sc, st, headline(refs, first.signal()),
                    refs, newest, expiresAt, null, null, null, tl, next(e.getKey(), st)));
            }
            summaries.add(new EngineSummary(e.getKey(), active, expired, signals, latest));
            if (all || e.getKey().equals(engine)) {
                total += engineIdeas.size();
                ideas.addAll(all ? engineIdeas.stream().filter(i -> !"EXPIRED".equals(i.status())).toList() : engineIdeas);
            }
        }

        var multibagger = multibaggerIdeas();
        if (!multibagger.isEmpty()) {
            long passes = multibagger.stream().filter(i -> "PASSES".equals(i.status())).count();
            summaries.add(new EngineSummary("MULTIBAGGER", (int) passes, multibagger.size() - (int) passes, multibagger.size(), now));
            if (all || "MULTIBAGGER".equals(engine)) {
                total += multibagger.size();
                ideas.addAll(all ? multibagger.stream().filter(i -> "PASSES".equals(i.status())).toList() : multibagger);
            }
        }

        var prepared = preparedOptionIdeas(now);
        if (!prepared.isEmpty()) {
            var existing = summaries.stream().filter(x -> "OPTIONS_POSITIONAL".equals(x.engine())).findFirst();
            existing.ifPresent(summaries::remove);
            var base = existing.orElse(new EngineSummary("OPTIONS_POSITIONAL", 0, 0, 0, null));
            summaries.add(new EngineSummary("OPTIONS_POSITIONAL", base.activeStocks(), base.expiredStocks(), base.signals(),
                base.latestAt(), prepared.size()));
            if (all || "OPTIONS_POSITIONAL".equals(engine)) { total += prepared.size(); ideas.addAll(prepared); }
        }

        ideas.sort(Comparator.comparingInt(Idea::score).reversed()
            .thenComparing(Idea::evaluatedAt, Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(Idea::symbol));
        var shown = ideas.subList(0, Math.min(cap, ideas.size())).stream().map(this::withPlan).toList();
        return new Ideas("mind.ideas.v1", true, now, all ? "ALL" : engine, total, shown, List.copyOf(summaries));
    }

    static String regimeText(String regime) {
        return switch (regime) {
            case "RANGE" -> "Range-bound market";
            case "TREND_UP" -> "Uptrend";
            case "TREND_DOWN" -> "Downtrend";
            case "EXPANSION" -> "Volatility expanding";
            default -> regime.replace('_', ' ').toLowerCase();
        };
    }

    /**
     * Index options prepared from the last completed daily bars while the market is closed: the structures that
     * fit the regime, to be priced at the next open. Never shown as a live setup and never priced from old quotes.
     */
    private List<Idea> preparedOptionIdeas(Instant now) {
        var cal = calendar.getIfAvailable();
        if (cal == null || cal.isInsideFnoSession(now)) return List.of(); // live engines own the session
        try {
            return jdbc.query("""
                SELECT underlying,regime,bar_at,prepared_at FROM mind_option_preparation
                WHERE state='WATCHLIST_ONLY' AND prepared_at>=? AND prepared_at<=?
                  AND underlying IN ('NSE_INDEX|Nifty 50','NSE_INDEX|Nifty Bank') ORDER BY underlying
                """, (r, n) -> {
                    String regime = r.getString(2);
                    var refs = in.aitradingsystem.tradingrooms.MindOptionPreparedHypotheses.forRegime(regime).stream()
                        .map(id -> { var g = MindStrategyGlossary.of(id); return new StrategyRef(g.code(), g.name(), g.plain()); })
                        .toList();
                    if (refs.isEmpty()) return null;
                    String name = r.getString(1).replaceFirst("^[A-Z_]+\\|", "");
                    return new Idea("OPTIONS_POSITIONAL", r.getString(1), "PREPARED", 50, "PREPARED",
                        regimeText(regime) + " on " + name + ": " + refs.size() + " option strategies fit",
                        refs, time(r, 4), null, null, "From last close", null, null,
                        "At the next open Mind prices these with live option quotes and keeps only those with fair prices and enough liquidity.");
                }, Timestamp.from(now.minusSeconds(4 * 86400L)), Timestamp.from(now))
                .stream().filter(Objects::nonNull).toList();
        } catch (org.springframework.dao.DataAccessException unavailable) { return List.of(); }
    }

    private boolean isExpired(String engine, List<Obs> list, Instant now) {
        if (list.stream().anyMatch(o -> o.expiresAt() != null)) return list.stream().noneMatch(o -> o.expiresAt() != null && o.expiresAt().isAfter(now));
        // Daily-candle ideas stay valid for 3 days after the signal bar was recorded.
        Instant newest = list.stream().map(Obs::evaluatedAt).max(Comparator.naturalOrder()).orElse(now);
        long days = engine.endsWith("_INTRADAY") ? 1 : 3;
        return newest.isBefore(now.minusSeconds(days * 86400L));
    }

    private Map<String, Trendlyne> trendlyneEffects(Instant now, Instant start) {
        var map = new HashMap<String, Trendlyne>();
        try {
            jdbc.query("""
                SELECT DISTINCT ON(engine,symbol) engine,symbol,effect,reason FROM mind_trendlyne_assessment
                WHERE assessed_at>=? AND assessed_at<=? ORDER BY engine,symbol,assessed_at DESC
                """, rs -> { map.put(rs.getString(1) + "|" + rs.getString(2), new Trendlyne(rs.getString(3), readable(rs.getString(4)))); },
                Timestamp.from(start), Timestamp.from(now));
        } catch (org.springframework.dao.DataAccessException missing) { /* no Trendlyne evidence */ }
        return map;
    }

    private static String readable(String reason) {
        if (reason == null) return null;
        String r = reason.trim();
        if (r.startsWith("[")) r = r.substring(1, r.endsWith("]") ? r.length() - 1 : r.length());
        return r.replace("\"", "").replace(",", "; ");
    }

    private List<Idea> multibaggerIdeas() {
        var f = flows.getIfAvailable();
        if (f == null) return List.of();
        try {
            var view = f.multibagger(40);
            var out = new ArrayList<Idea>();
            for (var r : view.rows()) {
                var v = r.verdict();
                String effect = v.effect().name();
                if (!"SUPPORTS".equals(effect) && !"NEUTRAL".equals(effect)) continue;
                boolean pass = "SUPPORTS".equals(effect);
                String size = ("NSE_SME".equals(r.board()) ? "SME · " : "") + (r.sizeClass() == null ? "" : r.sizeClass().charAt(0)
                    + r.sizeClass().substring(1).toLowerCase() + " cap") + (r.marketCapCr() == null ? "" : " · ₹" + r.marketCapCr().setScale(0, java.math.RoundingMode.HALF_UP) + " Cr");
                var refs = new ArrayList<StrategyRef>();
                for (String reason : v.reasons()) refs.add(new StrategyRef("TRENDLYNE", pass ? "Quality and growth" : "Close to passing", reason));
                out.add(new Idea("MULTIBAGGER", r.stockCode(), "LONG_RESEARCH", pass ? 82 : 58, pass ? "PASSES" : "CLOSE",
                    pass ? "Passes all quality and growth checks" : "Misses one check", refs,
                    v.providerAsOf() == null ? null : v.providerAsOf().atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant(),
                    null, null, size, null, new Trendlyne(effect, null),
                    "Research only: Mind waits for a chart signal before any paper buy."));
            }
            return out;
        } catch (RuntimeException unavailable) { return List.of(); }
    }

    private Idea withPlan(Idea i) {
        if (i.engine().equals("MULTIBAGGER") || i.strategies().isEmpty() || i.evaluatedAt() == null) return i;
        try {
            List<Plan> plans = List.of();
            String code = i.strategies().getFirst().code();
            if ("EQUITY_INTRADAY".equals(i.engine())) {
                plans = jdbc.query("""
                    SELECT reference_price,invalidation_price,target_price FROM mind_live_research_signal
                    WHERE trading_symbol=? AND evaluated_at>=? AND decision_posture='RESEARCH_ONLY'
                    ORDER BY evaluated_at DESC LIMIT 1
                    """, (r, n) -> new Plan(r.getBigDecimal(1), r.getBigDecimal(2), r.getBigDecimal(3)),
                    i.symbol(), Timestamp.from(i.evaluatedAt().minusSeconds(86400)));
            } else if (i.engine().startsWith("EQUITY_")) {
                plans = jdbc.query("""
                    SELECT c.entry_price,c.stop_price,c.target_price FROM research_scan_candidate c
                    JOIN instrument_master m ON m.instrument_id=c.instrument_id
                    WHERE m.trading_symbol=? AND c.strategy=? ORDER BY c.signal_candle_time DESC LIMIT 1
                    """, (r, n) -> new Plan(r.getBigDecimal(1), r.getBigDecimal(2), r.getBigDecimal(3)), i.symbol(), code);
            }
            if (plans.isEmpty()) return i;
            var p = plans.getFirst();
            return new Idea(i.engine(), i.symbol(), i.direction(), i.score(), i.status(), i.headline(), i.strategies(),
                i.evaluatedAt(), i.expiresAt(), p.entry(), p.entry() == null ? null : "Entry", p, i.trendlyne(), i.next());
        } catch (org.springframework.dao.DataAccessException unavailable) { return i; }
    }
}
