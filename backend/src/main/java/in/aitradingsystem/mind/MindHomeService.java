package in.aitradingsystem.mind;

import in.aitradingsystem.api.MindStrategyGlossary;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owner's PAPER home summary: Mind's track record, what it did (with the recorded reasons)
 * and which rooms are active. Read-only. Capital is counted as deployed: "invested" is the
 * cost of open trades, never a room's planned budget. Open trades are valued at the last
 * recorded exchange price with its time, so a closed market shows the last close, labelled.
 */
@Service
public class MindHomeService {
    public static final String CONTRACT_VERSION = "mind.home.v1";
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final int FEED_LIMIT = 30;

    public record Market(boolean cashSessionOpen, Instant nextOpenAt) {}
    public record Automation(boolean paperAutomated, boolean newEntriesHalted, boolean liveOrders) {}
    public record LastSession(LocalDate date, long realizedPnlPaise, int closedTrades) {}
    public record TrackRecord(long realizedPnlPaise, long openCostPaise, Long openValuePaise, Long openPnlPaise,
            Long totalPnlPaise, Instant valueAsOf, int openPositions, int unpricedPositions,
            int closedTrades, int wins, Double winRatePercent, Double bestTradePercent,
            Double worstTradePercent, Long peakCapitalPaise, Double returnOnPeakPercent, LastSession lastSession,
            List<Long> realizedCurvePaise, Double averageR, int rMeasuredTrades) {}
    /** One line of "What Mind did". Reasons are only what was recorded at the time. */
    public record Event(String id, Instant at, String kind, UUID roomId, String roomName, String symbol,
            Integer quantity, BigDecimal price, Long amountPaise, Long pnlPaise, Double pnlPercent,
            String strategyId, String strategyName, String strategyExplanation, String interval,
            Instant signalAt, BigDecimal signalPrice, BigDecimal stopPrice, BigDecimal targetPrice,
            String exitReason, Integer heldMinutes, BigDecimal entryPrice, String trendlyneEffect,
            String trendlyneReasons, String regime, Integer selectionScore, String exitProfile,
            String note, boolean mindSignalRecorded, Long plannedRiskPaise, Double rMultiple,
            Map<String, Object> evidence) {}
    public record Room(UUID id, String name, String focus, String engine, int openPositions,
            long openCostPaise, long realizedPnlPaise, int closedTrades, Instant lastActivityAt,
            Double averageR, Integer wins) {}
    public record Home(String contractVersion, Instant generatedAt, boolean liveMoney, Market market,
            Automation automation, TrackRecord record, List<Event> feed, List<Room> rooms, List<String> limitations) {}

    private final JdbcClient jdbc;
    private final MarketLastTickStore ticks;
    private final MarketSessionCalendar calendar;
    private final MindPaperPortfolioService portfolio;
    private final Clock clock;

    public MindHomeService(JdbcClient jdbc, MarketLastTickStore ticks, MarketSessionCalendar calendar,
            MindPaperPortfolioService portfolio, Clock clock) {
        this.jdbc = jdbc; this.ticks = ticks; this.calendar = calendar; this.portfolio = portfolio; this.clock = clock;
    }

    private record RoomRow(UUID id, String name, String focus, String engine) {}
    private record Pos(UUID room, long instrument, String symbol, int qty, long avgCostPaise) {}
    record Close(UUID room, Instant at, long pnl, long cost, Long plannedRisk) {
        Close(UUID room, Instant at, long pnl, long cost) { this(room, at, pnl, cost, null); }
        Double r() { return plannedRisk == null || plannedRisk <= 0 ? null : Math.round(pnl * 100.0 / plannedRisk) / 100.0; }
    }

    @Transactional(readOnly = true, timeout = 15)
    public Home inspect(UUID owner) {
        if (owner == null) throw new IllegalArgumentException("Owner required");
        Instant now = clock.instant();
        var limitations = new ArrayList<String>();
        var rooms = jdbc.sql("""
                SELECT id,name,focus,mind_engine FROM customer_trading_room
                WHERE user_id=:o AND mode='PAPER' AND archived_at IS NULL ORDER BY created_at LIMIT 100
                """).param("o", owner).query((rs, n) -> new RoomRow(rs.getObject(1, UUID.class),
                    rs.getString(2), rs.getString(3), rs.getString(4))).list();
        var roomNames = new HashMap<UUID, RoomRow>();
        rooms.forEach(r -> roomNames.put(r.id(), r));

        // Open equity positions, valued at the last recorded exchange price (any age, time reported).
        var positions = jdbc.sql("""
                SELECT p.room_id,p.instrument_id,COALESCE(i.trading_symbol,'#'||p.instrument_id),p.quantity,p.avg_cost_paise
                FROM customer_paper_manual_position p
                JOIN customer_trading_room r ON r.id=p.room_id AND r.user_id=p.user_id AND r.mode='PAPER' AND r.archived_at IS NULL
                LEFT JOIN instrument_master i ON i.instrument_id=p.instrument_id
                WHERE p.user_id=:o AND p.quantity<>0 LIMIT 1000
                """).param("o", owner).query((rs, n) -> new Pos(rs.getObject(1, UUID.class), rs.getLong(2),
                    rs.getString(3), rs.getInt(4), rs.getLong(5))).list();
        var marks = ticks.lastFor(positions.stream().map(Pos::instrument).distinct().toList());
        long openCost = 0, openValue = 0;
        int unpriced = 0;
        Instant oldestMark = null;
        var roomOpen = new HashMap<UUID, int[]>();
        var roomOpenCost = new HashMap<UUID, Long>();
        for (var p : positions) {
            long cost = Math.multiplyExact(p.avgCostPaise(), (long) Math.abs(p.qty()));
            openCost += cost;
            roomOpen.computeIfAbsent(p.room(), k -> new int[1])[0]++;
            roomOpenCost.merge(p.room(), cost, Long::sum);
            var t = marks.get(p.instrument());
            if (t == null || t.ltp() == null || t.ltp().signum() <= 0 || t.exchangeAt() == null) { unpriced++; continue; }
            long value = t.ltp().multiply(BigDecimal.valueOf(Math.abs(p.qty()))).movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
            openValue += value;
            if (oldestMark == null || t.exchangeAt().isBefore(oldestMark)) oldestMark = t.exchangeAt();
        }
        // Option baskets: cost and the indicative net exit value from the existing PAPER valuation.
        int openBaskets = 0;
        try {
            var options = portfolio.inspect(owner).combinedPaper().optionPositions();
            for (var o : options) {
                openCost += o.costBasisPaise();
                roomOpenCost.merge(o.roomId(), o.costBasisPaise(), Long::sum);
                if (o.indicativeNetExitValuePaise() == null) unpriced++;
                else openValue += o.indicativeNetExitValuePaise();
            }
        } catch (RuntimeException e) {
            limitations.add("OPTION_VALUATION_UNAVAILABLE");
        }
        var basketOpen = jdbc.sql("""
                SELECT room_id,count(*) FROM mind_option_paper_basket
                WHERE user_id=:o AND closed_at IS NULL GROUP BY room_id
                """).param("o", owner).query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        for (var b : basketOpen) { openBaskets += b.getValue(); roomOpen.computeIfAbsent(b.getKey(), k -> new int[1])[0] += b.getValue(); }

        // Closed trades: equity sells with realised P&L, plus closed option baskets.
        var closes = new ArrayList<Close>();
        closes.addAll(jdbc.sql("""
                SELECT o.room_id,o.created_at,o.realized_pnl_delta_paise,
                       GREATEST(o.notional_paise-o.realized_pnl_delta_paise,1),COALESCE(t.planned_risk_paise,rt.planned_risk_paise)
                FROM customer_paper_manual_order o
                JOIN customer_trading_room r ON r.id=o.room_id AND r.user_id=o.user_id AND r.mode='PAPER'
                LEFT JOIN mind_live_paper_trade t ON t.user_id=o.user_id AND t.exit_order_id=o.id
                LEFT JOIN mind_room_paper_trade rt ON rt.user_id=o.user_id AND rt.exit_order_id=o.id
                WHERE o.user_id=:o AND o.side='SELL' AND o.realized_pnl_delta_paise IS NOT NULL LIMIT 20000
                """).param("o", owner).query((rs, n) -> new Close(rs.getObject(1, UUID.class),
                    rs.getTimestamp(2).toInstant(), rs.getLong(3), rs.getLong(4),
                    (Long) rs.getObject(5, Long.class))).list());
        closes.addAll(jdbc.sql("""
                SELECT room_id,closed_at,realized_pnl_paise,GREATEST(COALESCE(locked_paise,1),1),planned_max_loss_paise
                FROM mind_option_paper_basket
                WHERE user_id=:o AND closed_at IS NOT NULL AND realized_pnl_paise IS NOT NULL LIMIT 20000
                """).param("o", owner).query((rs, n) -> new Close(rs.getObject(1, UUID.class),
                    rs.getTimestamp(2).toInstant(), rs.getLong(3), rs.getLong(4),
                    (Long) rs.getObject(5, Long.class))).list());
        long realized = 0;
        int wins = 0;
        Double best = null, worst = null;
        var roomRealized = new HashMap<UUID, Long>();
        var roomClosed = new HashMap<UUID, Integer>();
        var roomWins = new HashMap<UUID, Integer>();
        var roomR = new HashMap<UUID, double[]>();
        double rSum = 0;
        int rCount = 0;
        var bySession = new LinkedHashMap<LocalDate, long[]>();
        for (var c : closes) {
            realized += c.pnl();
            if (c.pnl() > 0) wins++;
            double pct = Math.round(c.pnl() * 10000.0 / c.cost()) / 100.0;
            best = best == null ? pct : Math.max(best, pct);
            worst = worst == null ? pct : Math.min(worst, pct);
            roomRealized.merge(c.room(), c.pnl(), Long::sum);
            roomClosed.merge(c.room(), 1, Integer::sum);
            if (c.pnl() > 0) roomWins.merge(c.room(), 1, Integer::sum);
            if (c.r() != null) {
                rSum += c.r(); rCount++;
                var rr = roomR.computeIfAbsent(c.room(), k -> new double[2]);
                rr[0] += c.r(); rr[1]++;
            }
            var d = c.at().atZone(IST).toLocalDate();
            var s = bySession.computeIfAbsent(d, k -> new long[2]);
            s[0] += c.pnl(); s[1]++;
        }
        LastSession last = bySession.keySet().stream().max(Comparator.naturalOrder())
            .map(d -> new LastSession(d, bySession.get(d)[0], (int) bySession.get(d)[1])).orElse(null);
        Long peak = peakCapital(owner);
        boolean valued = unpriced == 0;
        Long openPnl = valued ? openValue - openCost : null;
        Long total = valued ? realized + openPnl : null;
        Double returnOnPeak = total == null || peak == null || peak <= 0 ? null
            : Math.round(total * 10000.0 / peak) / 100.0;
        var record = new TrackRecord(realized, openCost, valued ? openValue : null, openPnl, total, oldestMark,
            positions.size() + openBaskets, unpriced, closes.size(), wins,
            closes.isEmpty() ? null : Math.round(wins * 1000.0 / closes.size()) / 10.0, best, worst,
            peak, returnOnPeak, last, curve(closes),
            rCount == 0 ? null : Math.round(rSum * 100.0 / rCount) / 100.0, rCount);

        var feed = feed(owner, roomNames);
        var roomActivity = new HashMap<UUID, Instant>();
        jdbc.sql("""
                SELECT room_id,max(at) FROM (
                  SELECT room_id,created_at at FROM customer_paper_manual_order WHERE user_id=:o
                  UNION ALL SELECT room_id,COALESCE(closed_at,created_at) FROM mind_option_paper_basket WHERE user_id=:o) a
                GROUP BY room_id
                """).param("o", owner).query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant()))
            .list().forEach(e -> roomActivity.put(e.getKey(), e.getValue()));
        var roomList = new ArrayList<Room>();
        for (var r : rooms) {
            roomList.add(new Room(r.id(), r.name(), r.focus(), r.engine(),
                roomOpen.containsKey(r.id()) ? roomOpen.get(r.id())[0] : 0,
                roomOpenCost.getOrDefault(r.id(), 0L), roomRealized.getOrDefault(r.id(), 0L),
                roomClosed.getOrDefault(r.id(), 0), roomActivity.get(r.id()),
                roomR.containsKey(r.id()) ? Math.round(roomR.get(r.id())[0] * 100.0 / roomR.get(r.id())[1]) / 100.0 : null,
                roomWins.getOrDefault(r.id(), 0)));
        }
        roomList.sort(Comparator.comparing((Room r) -> r.openPositions() > 0 ? 0 : 1)
            .thenComparing(Room::lastActivityAt, Comparator.nullsLast(Comparator.reverseOrder())));
        if (positions.size() >= 1000) limitations.add("OPEN_POSITIONS_TRUNCATED");
        if (unpriced > 0) limitations.add("SOME_OPEN_TRADES_UNPRICED");
        return new Home(CONTRACT_VERSION, now, false, market(now), automation(), record, feed,
            List.copyOf(roomList), List.copyOf(limitations));
    }

    /** Cumulative realised P&L after each closed trade, oldest first, at most 60 points. */
    static List<Long> curve(List<Close> closes) {
        var sorted = closes.stream().sorted(Comparator.comparing(Close::at)).toList();
        var points = new ArrayList<Long>();
        long sum = 0;
        for (var c : sorted) { sum += c.pnl(); points.add(sum); }
        if (points.size() <= 60) return List.copyOf(points);
        var out = new ArrayList<Long>();
        for (int i = 0; i < 60; i++) out.add(points.get((int) Math.round(i * (points.size() - 1) / 59.0)));
        return List.copyOf(out);
    }

    /** Most money Mind had in open trades at once, rebuilt from the order ledger (equity only). */
    private Long peakCapital(UUID owner) {
        var rows = jdbc.sql("""
                SELECT side,notional_paise,realized_pnl_delta_paise FROM customer_paper_manual_order o
                JOIN customer_trading_room r ON r.id=o.room_id AND r.user_id=o.user_id AND r.mode='PAPER'
                WHERE o.user_id=:o ORDER BY o.created_at,o.id LIMIT 50000
                """).param("o", owner).query((rs, n) -> new long[]{"BUY".equals(rs.getString(1)) ? 1 : -1,
                    rs.getLong(2), rs.getObject(3) == null ? 0 : rs.getLong(3)}).list();
        return peak(rows);
    }

    /** Rows of {+1 buy / -1 sell, notional, realised P&L}; a sell frees its cost (proceeds minus P&L). */
    static Long peak(List<long[]> rows) {
        long deployed = 0, peak = 0;
        for (var r : rows) {
            deployed += r[0] > 0 ? r[1] : -(r[1] - r[2]);
            if (deployed < 0) deployed = 0;
            peak = Math.max(peak, deployed);
        }
        return peak == 0 ? null : peak;
    }

    private List<Event> feed(UUID owner, Map<UUID, RoomRow> rooms) {
        var events = new ArrayList<Event>(jdbc.sql("""
                SELECT o.id,o.created_at,o.side,o.room_id,o.trading_symbol,o.quantity,o.fill_price,o.notional_paise,
                       o.realized_pnl_delta_paise,COALESCE(s.strategy_id,rt.strategy_id),
                       COALESCE(s.candle_interval,CASE WHEN rt.id IS NOT NULL AND rt.engine<>'MULTIBAGGER' THEN 'ONE_DAY' END),
                       COALESCE(s.candle_at,rt.signal_at),s.reference_price,
                       COALESCE(s.invalidation_price,rt.stop_price),COALESCE(s.target_price,rt.target_price),
                       COALESCE(t.exit_reason,rt.exit_reason),COALESCE(t.entry_at,rt.entry_at),e.fill_price,
                       t.trendlyne_effect,t.trendlyne_reasons,COALESCE(t.stop_price,rt.stop_price),
                       COALESCE(t.target_price,rt.target_price),(t.signal_id IS NOT NULL OR rt.id IS NOT NULL),
                       COALESCE(t.planned_risk_paise,rt.planned_risk_paise),
                       COALESCE(s.signal_reasons,rt.entry_context->'signalReasons')::text,
                       COALESCE(s.signal_context,rt.entry_context->'signalNumbers')::text,
                       COALESCE(t.entry_context,rt.entry_context)::text,COALESCE(t.exit_context,rt.exit_context)::text
                FROM customer_paper_manual_order o
                JOIN customer_trading_room r ON r.id=o.room_id AND r.user_id=o.user_id AND r.mode='PAPER'
                LEFT JOIN mind_live_paper_trade t ON t.user_id=o.user_id AND (t.entry_order_id=o.id OR t.exit_order_id=o.id)
                LEFT JOIN mind_room_paper_trade rt ON rt.user_id=o.user_id AND (rt.entry_order_id=o.id OR rt.exit_order_id=o.id)
                LEFT JOIN mind_live_research_signal s ON s.signal_id=t.signal_id
                LEFT JOIN customer_paper_manual_order e ON e.id=COALESCE(t.entry_order_id,rt.entry_order_id) AND o.side='SELL'
                WHERE o.user_id=:o ORDER BY o.created_at DESC LIMIT :n
                """).param("o", owner).param("n", FEED_LIMIT).query((rs, n) -> equity(rs, rooms)).list());
        events.addAll(jdbc.sql("""
                SELECT id,created_at,closed_at,room_id,underlying_symbol,strategy_id,entry_regime,selection_score,
                       trendlyne_effect,exit_profile,locked_paise,realized_pnl_paise,monitor_reason,signal_at,planned_max_loss_paise
                FROM mind_option_paper_basket WHERE user_id=:o ORDER BY COALESCE(closed_at,created_at) DESC LIMIT :n
                """).param("o", owner).param("n", FEED_LIMIT).query((rs, n) -> baskets(rs, rooms)).list()
            .stream().flatMap(List::stream).toList());
        events.addAll(jdbc.sql("""
                SELECT d.signal_id,d.decided_at,d.room_id,d.symbol,d.strategy_id,d.outcome,
                       COALESCE(s.reference_price,(d.detail->>'signalPrice')::numeric),
                       COALESCE(s.invalidation_price,(d.detail->>'stopPrice')::numeric),
                       COALESCE(s.target_price,(d.detail->>'targetPrice')::numeric),s.candle_at,s.candle_interval,
                       COALESCE(s.signal_reasons,d.detail->'signalReasons')::text,s.signal_context::text
                FROM mind_paper_decision d LEFT JOIN mind_live_research_signal s ON s.signal_id=d.signal_id
                WHERE d.user_id=:o ORDER BY d.decided_at DESC LIMIT :n
                """).param("o", owner).param("n", SKIP_LIMIT).query((rs, n) -> skipped(rs, rooms)).list());
        events.sort(Comparator.comparing(Event::at).reversed());
        return List.copyOf(events.subList(0, Math.min(FEED_LIMIT, events.size())));
    }

    static final int SKIP_LIMIT = 10;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** Recorded evidence as plain JSON maps; anything unreadable is left out rather than guessed. */
    static Map<String, Object> evidence(String reasons, String signal, String entry, String exit) {
        var out = new LinkedHashMap<String, Object>();
        put(out, "signalReasons", reasons);
        put(out, "signal", signal);
        put(out, "entry", entry);
        put(out, "exit", exit);
        return out;
    }

    private static void put(Map<String, Object> out, String key, String json) {
        if (json == null || json.isBlank()) return;
        try { out.put(key, JSON.readValue(json, Object.class)); } catch (Exception ignored) { }
    }

    private static Event skipped(ResultSet rs, Map<UUID, RoomRow> rooms) throws SQLException {
        UUID room = rs.getObject(3, UUID.class);
        String strategy = rs.getString(5);
        var g = strategy == null ? null : MindStrategyGlossary.of(strategy);
        Timestamp signalAt = rs.getTimestamp(10);
        return new Event(rs.getObject(1, UUID.class) + ":skip", rs.getTimestamp(2).toInstant(), "SKIP", room,
            rooms.containsKey(room) ? rooms.get(room).name() : null, rs.getString(4), null, null, null, null, null,
            strategy, g == null ? null : g.name(), g == null ? null : g.plain(), rs.getString(11),
            signalAt == null ? null : signalAt.toInstant(), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9),
            rs.getString(6), null, null, null, null, null, null, null, null, true, null, null,
            evidence(rs.getString(12), rs.getString(13), null, null));
    }

    private static Event equity(ResultSet rs, Map<UUID, RoomRow> rooms) throws SQLException {
        UUID room = rs.getObject(4, UUID.class);
        boolean sell = "SELL".equals(rs.getString(3));
        boolean linked = rs.getBoolean(23);
        String strategy = rs.getString(10);
        var g = strategy == null ? null : MindStrategyGlossary.of(strategy);
        Long pnl = sell && rs.getObject(9) != null ? rs.getLong(9) : null;
        long notional = rs.getLong(8);
        Double pct = pnl == null ? null : Math.round(pnl * 10000.0 / Math.max(notional - pnl, 1)) / 100.0;
        Instant at = rs.getTimestamp(2).toInstant();
        Timestamp entryAt = rs.getTimestamp(17);
        Integer held = sell && entryAt != null ? (int) java.time.Duration.between(entryAt.toInstant(), at).toMinutes() : null;
        BigDecimal stop = rs.getBigDecimal(21) != null ? rs.getBigDecimal(21) : rs.getBigDecimal(14);
        BigDecimal target = rs.getBigDecimal(22) != null ? rs.getBigDecimal(22) : rs.getBigDecimal(15);
        Timestamp signalAt = rs.getTimestamp(12);
        Long plannedRisk = (Long) rs.getObject(24, Long.class);
        String note = linked ? null : "No Mind signal is linked to this order (placed manually or by an older flow).";
        return new Event(rs.getObject(1, UUID.class).toString(), at, sell ? "SELL" : "BUY", room,
            rooms.containsKey(room) ? rooms.get(room).name() : null, rs.getString(5), rs.getInt(6),
            rs.getBigDecimal(7), notional, pnl, pct, strategy, g == null ? null : g.name(),
            g == null ? null : g.plain(), rs.getString(11), signalAt == null ? null : signalAt.toInstant(),
            rs.getBigDecimal(13), stop, target, sell ? rs.getString(16) : null, held,
            sell ? rs.getBigDecimal(18) : null, rs.getString(19), rs.getString(20), null, null, null, note, linked,
            plannedRisk, pnl == null || plannedRisk == null || plannedRisk <= 0 ? null : Math.round(pnl * 100.0 / plannedRisk) / 100.0,
            evidence(rs.getString(25), rs.getString(26), rs.getString(27), sell ? rs.getString(28) : null));
    }

    private static List<Event> baskets(ResultSet rs, Map<UUID, RoomRow> rooms) throws SQLException {
        UUID room = rs.getObject(4, UUID.class);
        String name = rooms.containsKey(room) ? rooms.get(room).name() : null;
        var g = MindStrategyGlossary.of(rs.getString(6));
        String id = rs.getObject(1, UUID.class).toString();
        Long locked = rs.getObject(11) == null ? null : rs.getLong(11);
        Timestamp signal = rs.getTimestamp(14);
        Long planned = (Long) rs.getObject(15, Long.class);
        var out = new ArrayList<Event>();
        out.add(new Event(id + ":open", rs.getTimestamp(2).toInstant(), "BASKET_OPEN", room, name, rs.getString(5),
            null, null, locked, null, null, rs.getString(6), g.name(), g.plain(), null,
            signal == null ? null : signal.toInstant(), null, null, null, null, null, null, rs.getString(9), null,
            rs.getString(7), rs.getObject(8) == null ? null : rs.getInt(8), rs.getString(10), null, true, planned, null, Map.of()));
        Timestamp closed = rs.getTimestamp(3);
        if (closed != null) {
            Long pnl = rs.getObject(12) == null ? null : rs.getLong(12);
            Double pct = pnl == null || locked == null || locked <= 0 ? null : Math.round(pnl * 10000.0 / locked) / 100.0;
            int held = (int) java.time.Duration.between(rs.getTimestamp(2).toInstant(), closed.toInstant()).toMinutes();
            out.add(new Event(id + ":close", closed.toInstant(), "BASKET_CLOSE", room, name, rs.getString(5), null, null,
                locked, pnl, pct, rs.getString(6), g.name(), g.plain(), null, null, null, null, null,
                rs.getString(13), held, null, rs.getString(9), null, rs.getString(7),
                rs.getObject(8) == null ? null : rs.getInt(8), rs.getString(10), null, true, planned,
                pnl == null || planned == null || planned <= 0 ? null : Math.round(pnl * 100.0 / planned) / 100.0, Map.of()));
        }
        return out;
    }

    private Market market(Instant now) {
        return new Market(calendar.isInsideCashSession(now), nextOpen(now, calendar::isTradingDay));
    }

    static Instant nextOpen(Instant now, java.util.function.Predicate<LocalDate> tradingDay) {
        var local = now.atZone(IST);
        LocalDate d = local.toLocalDate();
        if (!local.toLocalTime().isBefore(LocalTime.of(9, 15))) d = d.plusDays(1);
        for (int i = 0; i < 15 && !tradingDay.test(d); i++) d = d.plusDays(1);
        return d.atTime(9, 15).atZone(IST).toInstant();
    }

    private Automation automation() {
        var mode = jdbc.sql("SELECT active_mode||':'||order_execution_mode FROM trading_execution_mode WHERE id=1")
            .query(String.class).optional().orElse("");
        var halted = jdbc.sql("SELECT new_orders_halted FROM trading_control WHERE id=1")
            .query(Boolean.class).optional().orElse(true);
        return new Automation("PAPER:AUTOMATED".equals(mode), halted, false);
    }
}
