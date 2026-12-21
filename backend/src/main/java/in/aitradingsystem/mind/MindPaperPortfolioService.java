package in.aitradingsystem.mind;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.tradingrooms.CustomerPaperOrderService;
import in.aitradingsystem.tradingrooms.CustomerPaperFnoOrderService;
import in.aitradingsystem.tradingrooms.CustomerPaperWalletService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.HashMap;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Read-only aggregate of the owner's funded PAPER rooms for Mind Portfolio / Risk screens.
 * Virtual money only. Marks come from the last verified broker tick and carry their age;
 * a missing or stale mark is reported as such, never filled with a candle close.
 */
@Service
public class MindPaperPortfolioService {
    public static final String CONTRACT_VERSION = "mind.paper-portfolio.v1";
    static final Duration FRESH_MARK = Duration.ofSeconds(15);

    public record Position(UUID roomId, long instrumentId, String tradingSymbol, int quantity,
                           long avgCostPaise, long costBasisPaise, BigDecimal markPrice,
                           Instant markAt, String markState, Long marketValuePaise,
                           Long unrealizedPnlPaise) {}

    public record Room(UUID roomId, String name, long initialCashPaise, long availableCashPaise,
                       long realizedPnlPaise, boolean paused, int openPositions) {}

    /** Options are identified by their exact contract key, never a fabricated equity ID. */
    public record OptionPosition(UUID roomId, String instrumentKey, String optionType,
            LocalDate expiry, int lotSize, int quantity, long costBasisPaise,
            Long indicativeNetExitValuePaise, Long indicativeUnrealizedPnlPaise, String markState) {}

    /** Additive contract: keeps legacy equity-only metrics stable and avoids counting
     * option proceeds twice in other consumers of the existing v1 contract. */
    public record CombinedPaper(int positionCount, long reservedCashPaise, long costBasisPaise,
            Long marketValuePaise, Long unrealizedPnlPaise, Long equityPaise,
            Double grossExposurePercent, int staleOrMissingMarks, boolean inventoryComplete,
            List<OptionPosition> optionPositions) {}

    /** The automatic, non-configurable limits actually enforced by the PAPER path. */
    public record RiskPolicy(String perTradeRiskBudget, String maxSingleOrderExposure,
                             String maxQuoteAge, String maxSignalQuoteDivergence,
                             String sessionGate, String sizing, String exits, String liveTrading) {}

    public record Portfolio(String contractVersion, Instant generatedAt, boolean liveMoney,
                            int fundedRooms, long initialCashPaise, long availableCashPaise,
                            long realizedPnlPaise, long costBasisPaise, Long marketValuePaise,
                            Long unrealizedPnlPaise, Double grossExposurePercent,
                            int staleOrMissingMarks, List<Room> rooms, List<Position> positions,
                            RiskPolicy riskPolicy, CombinedPaper combinedPaper) {}

    private final JdbcClient jdbc;
    private final CustomerPaperWalletService wallets;
    private final CustomerPaperOrderService orders;
    private final MarketLastTickStore ticks;
    private final InstrumentMasterService instruments;
    private final Clock clock;
    private final Optional<CustomerPaperFnoOrderService> fno;

    public MindPaperPortfolioService(JdbcClient jdbc, CustomerPaperWalletService wallets,
            CustomerPaperOrderService orders, MarketLastTickStore ticks,
            InstrumentMasterService instruments, Clock clock) {
        this(jdbc, wallets, orders, ticks, instruments, clock, Optional.empty());
    }

    @Autowired
    public MindPaperPortfolioService(JdbcClient jdbc, CustomerPaperWalletService wallets,
            CustomerPaperOrderService orders, MarketLastTickStore ticks,
            InstrumentMasterService instruments, Clock clock, Optional<CustomerPaperFnoOrderService> fno) {
        this.jdbc = jdbc;
        this.wallets = wallets;
        this.orders = orders;
        this.ticks = ticks;
        this.instruments = instruments;
        this.clock = clock;
        this.fno = fno;
    }

    public Portfolio inspect(UUID owner) {
        Instant now = clock.instant();
        List<RoomRow> roomRows = jdbc.sql("""
                SELECT id,name FROM customer_trading_room
                WHERE user_id=:owner AND mode='PAPER' AND status='PAPER_FUNDED'
                ORDER BY created_at, id LIMIT 50
                """).param("owner", owner)
            .query((rs, row) -> new RoomRow(rs.getObject("id", UUID.class), rs.getString("name"))).list();
        List<Room> rooms = new ArrayList<>();
        List<CustomerPaperOrderService.Position> raw = new ArrayList<>();
        List<UUID> rawRooms = new ArrayList<>();
        long initial = 0, cash = 0, realized = 0, reserved = 0;
        List<OptionPosition> optionPositions = new ArrayList<>();
        boolean inventoryComplete = roomRows.size() < 50;
        for (RoomRow r : roomRows) {
            var wallet = wallets.get(owner, r.id());
            var positions = orders.positions(owner, r.id());
            positions.forEach(p -> { raw.add(p); rawRooms.add(r.id()); });
            if (positions.size() >= 300) inventoryComplete = false;
            var options = options(owner, r.id());
            if (options.size() >= 300) inventoryComplete = false;
            optionPositions.addAll(options);
            reserved = Math.addExact(reserved, wallet.reservedCashPaise());
            rooms.add(new Room(r.id(), r.name(), wallet.initialCashPaise(), wallet.availableCashPaise(),
                wallet.realizedPnlPaise(), wallet.halted(), positions.size()));
            initial += wallet.initialCashPaise();
            cash += wallet.availableCashPaise();
            realized += wallet.realizedPnlPaise();
        }
        Set<Long> ids = new LinkedHashSet<>();
        raw.forEach(p -> ids.add(p.instrumentId()));
        Map<Long, MarketLastTickStore.LastTick> marks = ids.isEmpty() ? Map.of() : ticks.lastFor(ids);
        Map<Long, Instrument> names = ids.isEmpty() ? Map.of() : instruments.activeInstrumentsByIds(ids);
        List<Position> positions = new ArrayList<>();
        long cost = 0, value = 0;
        boolean allMarked = true;
        int stale = 0;
        for (int i = 0; i < raw.size(); i++) {
            var p = raw.get(i);
            long basis = Math.multiplyExact(p.avgCostPaise(), (long) p.quantity());
            cost += basis;
            var tick = marks.get(p.instrumentId());
            String state;
            Long mv = null, upnl = null;
            if (tick == null || tick.ltp() == null || tick.ltp().signum() <= 0 || tick.exchangeAt() == null) {
                state = "MISSING";
            } else {
                state = !tick.exchangeAt().isAfter(now) && Duration.between(tick.exchangeAt(), now).compareTo(FRESH_MARK) <= 0 ? "FRESH" : "STALE";
                mv = tick.ltp().multiply(BigDecimal.valueOf(p.quantity())).movePointRight(2)
                    .setScale(0, RoundingMode.HALF_UP).longValueExact();
                upnl = mv - basis;
            }
            if (!"FRESH".equals(state)) stale++;
            if (mv == null) allMarked = false; else value += mv;
            Instrument instrument = names.get(p.instrumentId());
            positions.add(new Position(rawRooms.get(i), p.instrumentId(),
                instrument == null ? "#" + p.instrumentId() : instrument.tradingSymbol(), p.quantity(),
                p.avgCostPaise(), basis, tick == null ? null : tick.ltp(),
                tick == null ? null : tick.exchangeAt(), state, mv, upnl));
        }
        Long marketValue = allMarked ? value : null;
        Long unrealized = allMarked ? value - cost : null;
        Double exposure = initial == 0 ? null
            : Math.round((allMarked ? value : cost) * 10000.0 / initial) / 100.0;
        long combinedCost = cost, combinedValue = value;
        int combinedStale = stale;
        for (var option : optionPositions) {
            combinedCost = Math.addExact(combinedCost, option.costBasisPaise());
            if (option.indicativeNetExitValuePaise() == null) combinedStale++;
            else combinedValue = Math.addExact(combinedValue, option.indicativeNetExitValuePaise());
        }
        // Never report a total from incomplete, stale or unpriced positions.
        boolean completeValue = inventoryComplete && combinedStale == 0;
        Long combinedMarket = completeValue ? combinedValue : null;
        Long combinedPnl = completeValue ? Math.subtractExact(combinedValue, combinedCost) : null;
        Long combinedEquity = completeValue ? Math.addExact(Math.addExact(cash, reserved), combinedValue) : null;
        // The option liquidation estimate is net of modeled exit fees; do not
        // substitute it for the independently enforced gross exposure risk measure.
        Double combinedExposure = completeValue && optionPositions.isEmpty() ? exposure : null;
        var combined = new CombinedPaper(positions.size() + optionPositions.size(), reserved, combinedCost,
            combinedMarket, combinedPnl, combinedEquity, combinedExposure, combinedStale, inventoryComplete,
            List.copyOf(optionPositions));
        return new Portfolio(CONTRACT_VERSION, now, false, rooms.size(), initial, cash, realized, cost,
            marketValue, unrealized, exposure, stale, List.copyOf(rooms), List.copyOf(positions), POLICY, combined);
    }

    private List<OptionPosition> options(UUID owner, UUID room) {
        // Read retained positions even if the quotation/order bean is disabled.
        var stored = jdbc.sql("""
                SELECT instrument_key,option_type,expiry,lot_size,quantity,cost_basis_paise
                FROM customer_paper_fno_position
                WHERE room_id=:room AND user_id=:owner AND quantity>0
                ORDER BY expiry,instrument_key LIMIT 300
                """).param("room", room).param("owner", owner)
            .query((rs,n) -> new OptionPosition(room, rs.getString("instrument_key"),
                rs.getString("option_type"), rs.getObject("expiry",LocalDate.class),
                rs.getInt("lot_size"), rs.getInt("quantity"), rs.getLong("cost_basis_paise"),
                null,null,"MISSING")).list();
        if (stored.isEmpty() || fno.isEmpty()) return stored;
        var marks = new HashMap<String,CustomerPaperFnoOrderService.Position>();
        // Existing provider display-rights and fresh-quote gate is authoritative.
        for (var mark : fno.get().positions(owner, room)) marks.put(mark.instrumentKey(), mark);
        return stored.stream().map(p -> {
            var m = marks.get(p.instrumentKey());
            if (m == null || !m.priceFresh() || m.indicativeUnrealizedPnlPaise() == null ||
                m.quantity() != p.quantity() || m.costBasisPaise() != p.costBasisPaise()
                || !m.expiry().equals(p.expiry()) || !m.optionType().equals(p.optionType())
                || m.lotSize() != p.lotSize()) return p;
            long exit = Math.addExact(p.costBasisPaise(), m.indicativeUnrealizedPnlPaise());
            if (exit < 0) return p;
            return new OptionPosition(room,p.instrumentKey(),p.optionType(),p.expiry(),p.lotSize(),
                p.quantity(),p.costBasisPaise(),exit,m.indicativeUnrealizedPnlPaise(),"FRESH");
        }).toList();
    }

    private record RoomRow(UUID id, String name) {}

    static final RiskPolicy POLICY = new RiskPolicy(
        "Per room, no wallet: ₹500 risk intraday, ₹1,000 swing, ₹1,500 positional; ₹25,000 per multibagger; options 1 lot within ₹5,000 / ₹15,000 max loss",
        "Per trade: ₹50,000 intraday, ₹1,00,000 swing, ₹1,50,000 positional (no leverage, no cash limit)",
        "15 seconds, verified broker tick, inside cash session",
        "3% between signal close and live quote",
        "NSE/BSE cash session only; fills rejected outside it",
        "Automatic: risk per trade / (stop distance + charges), capped by the room's per-trade maximum",
        "Trend break, entry stop or target; one open entry per instrument",
        "Not available in Mind; LIVE is separately gated and not authorized");
}
