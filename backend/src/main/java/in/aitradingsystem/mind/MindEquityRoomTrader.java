package in.aitradingsystem.mind;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows;
import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict;
import in.aitradingsystem.tradingrooms.CustomerPaperOrderService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PAPER auto-trading for the Equity Swing, Equity Positional and Multibagger rooms. Virtual money only:
 * never imports a broker order client and only uses the PAPER order service. Size comes from
 * {@link PaperSizingPolicy}; there is no wallet. Every entry, exit and skipped candidate is recorded with
 * its reason. Swing and Positional take the day's best daily-scan candidates (quality over quantity);
 * Multibagger buys micro/nano caps whose Trendlyne checks pass.
 */
@Service
public class MindEquityRoomTrader {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** Long-horizon trend and breakout setups go to Positional (wider stops); the rest are Swing. */
    static final Set<String> POSITIONAL_STRATEGIES = Set.of("SWING_52W_HIGH_BREAKOUT_V1", "SWING_DONCHIAN_BREAKOUT_V1",
        "SWING_NEW_HIGH_VOLUME_V1", "SWING_EMA_CROSS_V1", "SWING_SUPERTREND_FLIP_V1", "SWING_ICHIMOKU_CLOUD_BREAKOUT_V1",
        "SWING_GOLDEN_REGIME_PULLBACK_V1");
    static final int CANDIDATES_PER_DAY = 40;
    static final BigDecimal MAX_DRIFT_PERCENT = new BigDecimal("3");
    static final BigDecimal COST_RATE = new BigDecimal("0.001");
    static final BigDecimal MULTIBAGGER_EXIT_DRAWDOWN = new BigDecimal("0.65");

    public record Room(UUID id, UUID owner, String engine) {}
    public record Candidate(String sourceRef, long instrumentId, String symbol, String strategy, BigDecimal entry,
            BigDecimal stop, BigDecimal target, BigDecimal score, List<String> reasons, Instant signalAt) {}
    public record OpenTrade(UUID id, UUID room, UUID owner, String engine, long instrumentId, String symbol, int quantity,
            BigDecimal entryPrice, BigDecimal stop, BigDecimal target, Instant enteredAt, int maxHoldDays, String stockCode) {}
    public record Result(String state, UUID orderId) {}

    private final JdbcClient jdbc;
    private final CustomerPaperOrderService orders;
    private final InstrumentMasterService instruments;
    private final MarketLastTickStore ticks;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final int dailyEntries;
    private TrendlyneMindResearchFlows trendlyne;

    public MindEquityRoomTrader(JdbcClient jdbc, CustomerPaperOrderService orders, InstrumentMasterService instruments,
            MarketLastTickStore ticks, MarketSessionCalendar calendar, Clock clock,
            @Value("${app.mind.equity-rooms.daily-entries:10}") int dailyEntries) {
        this.jdbc = jdbc; this.orders = orders; this.instruments = instruments; this.ticks = ticks;
        this.calendar = calendar; this.clock = clock; this.dailyEntries = Math.max(1, Math.min(dailyEntries, 50));
    }

    @Autowired(required = false)
    void setTrendlyne(TrendlyneMindResearchFlows trendlyne) { this.trendlyne = trendlyne; }

    /** PAPER automation must be on and the global entry halt off for new entries. */
    public boolean automationOn() {
        var mode = jdbc.sql("SELECT active_mode||':'||order_execution_mode FROM trading_execution_mode WHERE id=1")
            .query(String.class).optional().orElse("");
        var halted = jdbc.sql("SELECT new_orders_halted FROM trading_control WHERE id=1").query(Boolean.class).optional().orElse(true);
        return "PAPER:AUTOMATED".equals(mode) && !halted;
    }

    public List<Room> rooms() {
        return jdbc.sql("""
            SELECT r.id,r.user_id,r.mind_engine FROM customer_trading_room r
            JOIN customer_paper_account a ON a.room_id=r.id AND a.user_id=r.user_id AND a.halted=FALSE
            JOIN app_user u ON u.id=r.user_id AND u.status='ACTIVE' AND u.role='CUSTOMER'
            WHERE r.mode='PAPER' AND r.status='PAPER_FUNDED' AND r.archived_at IS NULL AND r.market_scope='EQUITY'
              AND r.mind_engine IN ('EQUITY_SWING','EQUITY_POSITIONAL','MULTIBAGGER')
            ORDER BY r.created_at
            """).query((rs, n) -> new Room(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3))).list();
    }

    /** Entry window: from 09:20 until 15:00 IST on a trading day. */
    public boolean entryWindow(Instant now) {
        if (!calendar.isInsideCashSession(now)) return false;
        var t = now.atZone(IST).toLocalTime();
        return !t.isBefore(LocalTime.of(9, 20)) && t.isBefore(LocalTime.of(15, 0));
    }

    public int enteredToday(Room room, Instant now) {
        var start = now.atZone(IST).toLocalDate().atStartOfDay(IST).toInstant();
        return jdbc.sql("SELECT count(*)::int FROM mind_room_paper_trade WHERE room_id=:r AND entry_at>=:s")
            .param("r", room.id()).param("s", Timestamp.from(start)).query(Integer.class).single();
    }

    public int dailyEntryLimit() { return dailyEntries; }

    /** The latest completed daily scan's candidates for this room, best score first, one per stock. */
    public List<Candidate> scanCandidates(Room room, Instant now) {
        LocalDate today = now.atZone(IST).toLocalDate();
        LocalDate previous = previousTradingDay(today);
        boolean positional = "EQUITY_POSITIONAL".equals(room.engine());
        var rows = jdbc.sql("""
            WITH latest AS (
              SELECT max(c.signal_candle_time) AS at FROM research_scan_candidate c
              JOIN research_scan_run r ON r.id=c.scan_run_id
              WHERE r.interval='ONE_DAY' AND r.status IN ('SUCCEEDED','PARTIAL') AND c.signal_candle_time<:today)
            SELECT DISTINCT ON (c.instrument_id) c.instrument_id,c.trading_symbol,c.strategy,c.entry_price,c.stop_price,
                   c.target_price,c.score,c.reasons,c.signal_candle_time
            FROM research_scan_candidate c JOIN research_scan_run r ON r.id=c.scan_run_id, latest
            WHERE r.interval='ONE_DAY' AND r.status IN ('SUCCEEDED','PARTIAL') AND c.signal_candle_time=latest.at
              AND c.entry_price>0 AND c.stop_price>0 AND c.target_price>c.entry_price AND c.stop_price<c.entry_price
            ORDER BY c.instrument_id, c.score DESC NULLS LAST, c.created_at DESC
            """).param("today", Timestamp.from(today.atStartOfDay(IST).toInstant()))
            .query((rs, n) -> new Candidate(null, rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), reasons(rs.getString(8)),
                rs.getTimestamp(9).toInstant())).list();
        var out = new ArrayList<Candidate>();
        for (var c : rows) {
            // Daily bars are stamped at midnight IST of their session; only the previous session's signals are fresh.
            if (!c.signalAt().atZone(IST).toLocalDate().equals(previous)) continue;
            if (POSITIONAL_STRATEGIES.contains(c.strategy()) != positional) continue;
            out.add(new Candidate("SCAN:" + previous + ":" + c.instrumentId(), c.instrumentId(), c.symbol(), c.strategy(),
                c.entry(), c.stop(), c.target(), c.score(), c.reasons(), c.signalAt()));
        }
        out.sort((a, b) -> b.score() == null ? -1 : a.score() == null ? 1 : b.score().compareTo(a.score()));
        // Quality over quantity: only the best-scored candidates are considered each day.
        return List.copyOf(out.subList(0, Math.min(CANDIDATES_PER_DAY, out.size())));
    }

    /** Multibagger: micro/nano caps whose Trendlyne checks pass, resolved to an active NSE listing. */
    public List<Candidate> multibaggerCandidates(Instant now) {
        if (trendlyne == null) return List.of();
        LocalDate today = now.atZone(IST).toLocalDate();
        var out = new ArrayList<Candidate>();
        for (var row : trendlyne.multibagger(500).rows()) {
            if (row.verdict() == null || row.verdict().effect() != TrendlyneResearchVerdict.Effect.SUPPORTS) continue;
            if (!"MICRO".equals(row.sizeClass()) && !"NANO".equals(row.sizeClass())) continue;
            var inst = jdbc.sql("""
                SELECT instrument_id,trading_symbol FROM instrument_master WHERE exchange='NSE' AND active=TRUE
                  AND trading_symbol IN (:a,:b,:c,:d,:e) ORDER BY instrument_id LIMIT 1
                """).param("a", row.stockCode()).param("b", row.stockCode() + "-EQ").param("c", row.stockCode() + "-BE")
                .param("d", row.stockCode() + "-SM").param("e", row.stockCode() + "-ST")
                .query((rs, n) -> new Object[]{rs.getLong(1), rs.getString(2)}).optional().orElse(null);
            if (inst == null) continue;
            var reasons = new ArrayList<String>(row.verdict().reasons());
            out.add(new Candidate("MB:" + today + ":" + row.stockCode(), (Long) inst[0], (String) inst[1],
                "FUNDAMENTAL_QUALITY_V1", null, null, null, null, reasons, now));
        }
        return out;
    }

    /** One entry in its own transaction: checks, sizing, PAPER fill and the trade card, together. */
    @Transactional
    public Result enter(Room room, Candidate c) {
        Instant now = clock.instant();
        if (Boolean.TRUE.equals(jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_room_paper_trade WHERE room_id=:r AND (source_ref=:s
              OR (instrument_id=:i AND exit_order_id IS NULL)))
            """).param("r", room.id()).param("s", c.sourceRef()).param("i", c.instrumentId()).query(Boolean.class).single()))
            return new Result("ALREADY_PROCESSED", null);
        // A size or rule rejection does not change during the day; price moves (drift) are retried.
        if (Boolean.TRUE.equals(jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_paper_decision WHERE room_id=:r AND signal_id=:s AND outcome LIKE 'SIZING_%')
            """).param("r", room.id()).param("s", UUID.nameUUIDFromBytes(c.sourceRef().getBytes(StandardCharsets.UTF_8)))
            .query(Boolean.class).single())) return new Result("ALREADY_DECIDED", null);
        var tick = ticks.lastFor(List.of(c.instrumentId())).get(c.instrumentId());
        if (tick == null || tick.ltp() == null || tick.ltp().signum() <= 0 || tick.exchangeAt() == null
                || Duration.between(tick.exchangeAt(), now).abs().compareTo(Duration.ofSeconds(15)) > 0)
            return new Result("QUOTE_NOT_FRESH", null);
        var instrument = instruments.requireActiveInstrument(c.instrumentId());
        BigDecimal price = tick.ltp();
        BigDecimal drift = null;
        if (c.entry() != null) {
            drift = price.subtract(c.entry()).abs().multiply(BigDecimal.valueOf(100)).divide(c.entry(), 4, RoundingMode.HALF_UP);
            if (drift.compareTo(MAX_DRIFT_PERCENT) > 0) return decide(room, c, "QUOTE_OR_PROTECTION_INVALID");
            if (price.compareTo(c.stop()) <= 0 || price.compareTo(c.target()) >= 0) return decide(room, c, "QUOTE_OR_PROTECTION_INVALID");
        }
        var sized = PaperSizingPolicy.equity(room.engine(), price, c.stop(), price.multiply(COST_RATE));
        if (sized.quantity() < 1) return decide(room, c, "SIZING_" + sized.skipReason());
        // Indicator numbers on the daily bars up to the signal, for the trade card. Read before the order.
        var bars = new ArrayList<in.aitradingsystem.marketdata.MarketCandle>(jdbc.sql("""
            SELECT candle_time,open_price,high_price,low_price,close_price,volume FROM market_candle
            WHERE instrument_id=:i AND interval='ONE_DAY' AND candle_time<=:at ORDER BY candle_time DESC LIMIT 60
            """).param("i", c.instrumentId()).param("at", Timestamp.from(c.signalAt()))
            .query((rs, n) -> new in.aitradingsystem.marketdata.MarketCandle(0, c.instrumentId(), "NSE", c.symbol(), "",
                null, "ONE_DAY", rs.getTimestamp(1).toInstant(), rs.getBigDecimal(2), rs.getBigDecimal(3),
                rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getLong(6), "MARKET_CANDLE", rs.getTimestamp(1).toInstant()))
            .list());
        java.util.Collections.reverse(bars);
        var numbers = SignalFeatures.daily(bars);
        BigDecimal limit = aligned(price, instrument.tickSize());
        var fill = orders.submit(room.owner(), room.id(), key("entry", c.sourceRef(), room.id()), c.instrumentId(),
            "BUY", sized.quantity(), limit);
        if (fill.quantity() != sized.quantity()) throw new IllegalStateException("Entry quantity mismatch");
        long plannedRisk = c.stop() == null ? PaperSizingPolicy.paise(fill.fillPrice().multiply(BigDecimal.valueOf(fill.quantity()))
                .multiply(BigDecimal.ONE.subtract(MULTIBAGGER_EXIT_DRAWDOWN)))
            : PaperSizingPolicy.paise(fill.fillPrice().subtract(c.stop()).add(fill.fillPrice().multiply(COST_RATE))
                .multiply(BigDecimal.valueOf(fill.quantity())));
        var ctx = new LinkedHashMap<String, Object>();
        var checks = new LinkedHashMap<String, Object>();
        if (drift != null) {
            checks.put("priceDriftPercent", drift.setScale(2, RoundingMode.HALF_UP).doubleValue());
            checks.put("maxPriceDriftPercent", 3);
        }
        checks.put("entryWindow", "09:20 to 15:00");
        if (c.score() != null) checks.put("scanScore", c.score().doubleValue());
        ctx.put("checks", checks);
        var sizing = new LinkedHashMap<String, Object>();
        var rule = PaperSizingPolicy.rule(room.engine());
        sizing.put("rule", room.engine() + ":" + rule.method());
        if (rule.riskPaise() > 0) sizing.put("riskPerTradePaise", rule.riskPaise());
        if (rule.fixedInvestPaise() > 0) sizing.put("fixedInvestPaise", rule.fixedInvestPaise());
        sizing.put("quantity", fill.quantity());
        sizing.put("investPaise", fill.notionalPaise());
        sizing.put("plannedRiskPaise", plannedRisk);
        if (c.stop() != null) sizing.put("stopDistancePercent", SignalFeatures.round(fill.fillPrice().subtract(c.stop())
            .multiply(BigDecimal.valueOf(100)).divide(fill.fillPrice(), 4, RoundingMode.HALF_UP).doubleValue(), 2));
        ctx.put("sizing", sizing);
        ctx.put("signalReasons", c.reasons());
        if (!numbers.isEmpty()) ctx.put("signalNumbers", numbers);
        jdbc.sql("""
            INSERT INTO mind_room_paper_trade(id,user_id,room_id,engine,instrument_id,symbol,strategy_id,source_ref,quantity,
              entry_order_id,entry_at,entry_price,stop_price,target_price,planned_risk_paise,max_hold_days,signal_at,entry_context)
            VALUES(:id,:u,:r,:e,:i,:sym,:st,:src,:q,:o,:at,:p,:stop,:tgt,:risk,:hold,:sig,:ctx::jsonb)
            """).param("id", UUID.randomUUID()).param("u", room.owner()).param("r", room.id()).param("e", room.engine())
            .param("i", c.instrumentId()).param("sym", c.symbol()).param("st", c.strategy()).param("src", c.sourceRef())
            .param("q", fill.quantity()).param("o", fill.id()).param("at", Timestamp.from(fill.createdAt()))
            .param("p", fill.fillPrice()).param("stop", c.stop()).param("tgt", c.target()).param("risk", plannedRisk)
            .param("hold", maxHoldDays(room.engine())).param("sig", Timestamp.from(c.signalAt()))
            .param("ctx", MindLiveResearchSignalStore.json(ctx)).update();
        return new Result("ENTRY_FILLED", fill.id());
    }

    public List<OpenTrade> openTrades() {
        return jdbc.sql("""
            SELECT t.id,t.room_id,t.user_id,t.engine,t.instrument_id,t.symbol,t.quantity,t.entry_price,t.stop_price,
                   t.target_price,t.entry_at,t.max_hold_days,t.source_ref
            FROM mind_room_paper_trade t JOIN customer_trading_room r ON r.id=t.room_id AND r.archived_at IS NULL
            WHERE t.exit_order_id IS NULL ORDER BY t.entry_at
            """).query((rs, n) -> new OpenTrade(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getLong(5), rs.getString(6), rs.getInt(7), rs.getBigDecimal(8), rs.getBigDecimal(9),
                rs.getBigDecimal(10), rs.getTimestamp(11).toInstant(), rs.getInt(12), stockCode(rs.getString(13)))).list();
    }

    /** Why an open trade should close now, or null to keep holding. */
    public String exitReason(OpenTrade t, BigDecimal price, Instant now, TrendlyneResearchVerdict.Effect thesis) {
        if (t.stop() != null && price.compareTo(t.stop()) <= 0) return "STOP_LOSS";
        if (t.target() != null && price.compareTo(t.target()) >= 0) return "TARGET";
        if ("MULTIBAGGER".equals(t.engine())) {
            if (price.compareTo(t.entryPrice().multiply(MULTIBAGGER_EXIT_DRAWDOWN)) <= 0) return "DRAWDOWN_LIMIT";
            if (thesis == TrendlyneResearchVerdict.Effect.CAUTION) return "THESIS_FAILED";
        }
        if (t.maxHoldDays() > 0 && tradingDaysBetween(t.enteredAt().atZone(IST).toLocalDate(),
                now.atZone(IST).toLocalDate()) >= t.maxHoldDays()) return "TIME_EXIT";
        return null;
    }

    @Transactional
    public Result exit(OpenTrade t, TrendlyneResearchVerdict.Effect thesis) {
        Instant now = clock.instant();
        if (!calendar.isInsideCashSession(now)) return new Result("MARKET_CLOSED", null);
        var tick = ticks.lastFor(List.of(t.instrumentId())).get(t.instrumentId());
        if (tick == null || tick.ltp() == null || tick.ltp().signum() <= 0 || tick.exchangeAt() == null
                || Duration.between(tick.exchangeAt(), now).abs().compareTo(Duration.ofSeconds(15)) > 0)
            return new Result("QUOTE_NOT_FRESH", null);
        String reason = exitReason(t, tick.ltp(), now, thesis);
        if (reason == null) return new Result("HOLD", null);
        var instrument = instruments.requireActiveInstrument(t.instrumentId());
        var fill = orders.submit(t.owner(), t.room(), key("exit", t.id().toString(), t.room()), t.instrumentId(),
            "SELL", t.quantity(), aligned(tick.ltp(), instrument.tickSize()));
        if (fill.quantity() != t.quantity()) throw new IllegalStateException("Exit quantity mismatch");
        var ctx = new LinkedHashMap<String, Object>();
        ctx.put("entryPrice", t.entryPrice());
        ctx.put("exitPrice", fill.fillPrice());
        int changed = jdbc.sql("""
            UPDATE mind_room_paper_trade SET exit_order_id=:o,exit_at=:at,exit_reason=:reason,exit_context=:ctx::jsonb
            WHERE id=:id AND exit_order_id IS NULL
            """).param("o", fill.id()).param("at", Timestamp.from(fill.createdAt())).param("reason", reason)
            .param("ctx", MindLiveResearchSignalStore.json(ctx)).param("id", t.id()).update();
        if (changed != 1) throw new IllegalStateException("Exit reconciliation failed");
        return new Result(reason, fill.id());
    }

    /** A candidate that was not traded, recorded once with its reason. */
    Result decide(Room room, Candidate c, String outcome) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("sourceRef", c.sourceRef());
        if (c.entry() != null) detail.put("signalPrice", c.entry());
        if (c.stop() != null) detail.put("stopPrice", c.stop());
        if (c.target() != null) detail.put("targetPrice", c.target());
        detail.put("signalReasons", c.reasons());
        jdbc.sql("""
            INSERT INTO mind_paper_decision(room_id,user_id,signal_id,engine,symbol,strategy_id,decided_at,outcome,detail)
            VALUES(:r,:u,:s,:e,:sym,:st,now(),:o,:d::jsonb) ON CONFLICT (room_id,signal_id) DO NOTHING
            """).param("r", room.id()).param("u", room.owner())
            .param("s", UUID.nameUUIDFromBytes(c.sourceRef().getBytes(StandardCharsets.UTF_8))).param("e", room.engine())
            .param("sym", c.symbol()).param("st", c.strategy()).param("o", outcome.length() > 80 ? outcome.substring(0, 80) : outcome)
            .param("d", MindLiveResearchSignalStore.json(detail)).update();
        return new Result(outcome, null);
    }

    static int maxHoldDays(String engine) {
        return switch (engine) { case "EQUITY_SWING" -> 15; case "EQUITY_POSITIONAL" -> 60; default -> 0; };
    }

    static List<String> reasons(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split("\\|")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    static String stockCode(String sourceRef) {
        if (sourceRef == null || !sourceRef.startsWith("MB:")) return null;
        int i = sourceRef.lastIndexOf(':');
        return i < 0 ? null : sourceRef.substring(i + 1);
    }

    static BigDecimal aligned(BigDecimal price, BigDecimal tick) {
        if (tick == null || tick.signum() <= 0) throw new IllegalArgumentException("Verified tick size required");
        return price.divide(tick, 0, RoundingMode.DOWN).multiply(tick).stripTrailingZeros();
    }

    static String key(String kind, String ref, UUID room) {
        return "mind-" + kind + "-" + UUID.nameUUIDFromBytes((kind + "|" + ref + "|" + room).getBytes(StandardCharsets.UTF_8));
    }

    LocalDate previousTradingDay(LocalDate today) {
        LocalDate d = today.minusDays(1);
        for (int i = 0; i < 15 && !calendar.isTradingDay(d); i++) d = d.minusDays(1);
        return d;
    }

    int tradingDaysBetween(LocalDate from, LocalDate to) {
        int n = 0;
        for (LocalDate d = from.plusDays(1); !d.isAfter(to) && n < 400; d = d.plusDays(1)) if (calendar.isTradingDay(d)) n++;
        return n;
    }

    /** Current Trendlyne effect per multibagger stock code, for thesis exits. Empty when unavailable. */
    public Map<String, TrendlyneResearchVerdict.Effect> multibaggerEffects() {
        if (trendlyne == null) return Map.of();
        var out = new java.util.HashMap<String, TrendlyneResearchVerdict.Effect>();
        for (var row : trendlyne.multibagger(500).rows())
            if (row.verdict() != null) out.put(row.stockCode(), row.verdict().effect());
        return out;
    }
}
