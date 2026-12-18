package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Long-only daily equity PAPER execution from completed research. */
@Service
public class MindSwingPaperService {
    private static final Duration MAX_QUOTE_AGE = Duration.ofSeconds(15);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final JdbcClient jdbc;
    private final CustomerPaperOrderService orders;
    private final InstrumentMasterService instruments;
    private final MarketLastTickStore ticks;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final String ownerId;

    public MindSwingPaperService(JdbcClient jdbc, CustomerPaperOrderService orders,
            InstrumentMasterService instruments,
            MarketLastTickStore ticks, MarketSessionCalendar calendar, Clock clock,
            @Value("${minttick.owner-feed.user-id:}") String ownerId) {
        this.jdbc=jdbc; this.orders=orders; this.instruments=instruments;
        this.ticks=ticks; this.calendar=calendar; this.clock=clock;
        this.ownerId=ownerId;
    }

    record Candidate(long id, long instrument, String symbol, String strategy,
            BigDecimal entry, BigDecimal stop, BigDecimal target, Instant scanAt, Instant candleAt) {}
    record OpenTrade(UUID id, long instrument, int quantity, BigDecimal stop,
            BigDecimal target, Instant entryAt, Instant exitDueAt) {}
    record Room(UUID owner, UUID id, String kind) {}

    public List<Room> rooms() {
        UUID owner;
        try { owner=UUID.fromString(ownerId); } catch(RuntimeException invalid) { return List.of(); }
        return jdbc.sql("""
            SELECT r.user_id,r.id,r.room_kind FROM customer_trading_room r
            JOIN customer_paper_account a ON a.room_id=r.id AND a.user_id=r.user_id
            JOIN app_user u ON u.id=r.user_id
            WHERE r.room_kind IN ('EQUITY_SWING','EQUITY_POSITIONAL','EQUITY_MULTIBAGGER') AND r.mode='PAPER'
              AND r.status='PAPER_FUNDED' AND a.halted=FALSE
              AND u.status='ACTIVE' AND u.role='CUSTOMER'
              AND r.name=CASE r.room_kind
                WHEN 'EQUITY_SWING' THEN 'Mind Auto · Equity Swing · PAPER'
                WHEN 'EQUITY_POSITIONAL' THEN 'Mind Auto · Equity Positional · PAPER'
                ELSE 'Mind Auto · Multibagger · PAPER' END
              AND r.user_id=:owner
            """).param("owner",owner).query((rs,n)->new Room(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3))).list();
    }

    public List<Long> candidates() {
        Instant now=clock.instant();
        return jdbc.sql("""
            SELECT c.id FROM research_scan_candidate c JOIN research_scan_run run ON run.id=c.scan_run_id
            JOIN instrument_catalogue_state s ON s.singleton_id=1 AND s.active_version=c.catalogue_version
            JOIN instrument_master i ON i.instrument_id=c.instrument_id AND i.catalogue_version=c.catalogue_version
            WHERE c.interval='ONE_DAY' AND run.status IN ('SUCCEEDED','PARTIAL')
              AND run.completed_at>=:since AND c.signal_candle_time>=:candleSince
              AND i.active=TRUE AND i.exchange='NSE' AND i.trading_symbol=c.trading_symbol
              AND c.data_cutoff_at IS NOT NULL
              AND c.exchange='NSE' AND c.stop_price>0 AND c.target_price>c.entry_price
              AND c.entry_price>c.stop_price
            ORDER BY run.completed_at DESC,c.score DESC,c.id DESC LIMIT 50
            """).param("since",Timestamp.from(now.minus(Duration.ofHours(96))))
            .param("candleSince",Timestamp.from(now.minus(Duration.ofDays(5))))
            .query(Long.class).list();
    }

    public List<UUID> openTrades(UUID owner,UUID room) {
        return jdbc.sql("""
            SELECT id FROM mind_swing_paper_trade WHERE user_id=:owner AND room_id=:room
            AND exit_order_id IS NULL ORDER BY entry_at LIMIT 100
            """).param("owner",owner).param("room",room).query(UUID.class).list();
    }

    private boolean authority(boolean entry) {
        String mode=jdbc.sql("SELECT active_mode||':'||order_execution_mode FROM trading_execution_mode WHERE id=1 FOR SHARE")
            .query(String.class).optional().orElse("");
        if (!(entry ? "PAPER:AUTOMATED".equals(mode)
                : ("PAPER:AUTOMATED".equals(mode)||"PAPER:MANUAL".equals(mode)))) return false;
        return !entry || !jdbc.sql("SELECT new_orders_halted FROM trading_control WHERE id=1 FOR SHARE")
            .query(Boolean.class).optional().orElse(true);
    }

    private BigDecimal freshPrice(long instrument) {
        var tick=ticks.lastFor(List.of(instrument)).get(instrument);
        Instant now=clock.instant();
        if(tick==null||tick.ltp()==null||tick.ltp().signum()<=0||tick.exchangeAt()==null
                ||tick.exchangeAt().isAfter(now.plusSeconds(2))
                ||Duration.between(tick.exchangeAt(),now).compareTo(MAX_QUOTE_AGE)>0
                ||!calendar.isInsideCashSession(tick.exchangeAt())) return null;
        return tick.ltp();
    }

    private BigDecimal marketableLimit(long instrument,BigDecimal price,boolean buy) {
        BigDecimal tick=instruments.requireActiveInstrument(instrument).tickSize();
        if(tick==null||tick.signum()<=0) throw new IllegalStateException("Missing equity tick size");
        BigDecimal proposed=buy?price.add(tick):price.subtract(tick).max(tick);
        return proposed.divide(tick,0,buy?RoundingMode.CEILING:RoundingMode.FLOOR)
            .multiply(tick).setScale(Math.min(4,tick.scale()),RoundingMode.UNNECESSARY);
    }

    boolean latestCompletedBar(Instant candle,Instant now) {
        if(candle==null) return false;
        LocalDate day=now.atZone(IST).toLocalDate();
        for(int i=0;i<8;i++,day=day.minusDays(1)) {
            var session=calendar.session(day);
            if(session.tradingDay()&&!session.close().toInstant().isAfter(now))
                return candle.atZone(IST).toLocalDate().equals(day);
        }
        return false;
    }

    @Transactional
    public boolean enter(UUID owner,UUID room,long candidateId) {
        if(!authority(true)||!calendar.isInsideCashSession(clock.instant())) return false;
        var authorizedRoom=rooms().stream().filter(r->r.owner().equals(owner)&&r.id().equals(room))
            .findFirst();
        if(authorizedRoom.isEmpty()) return false;
        var rows=jdbc.sql("""
            SELECT c.id,c.instrument_id,c.trading_symbol,c.strategy,c.entry_price,c.stop_price,c.target_price,
                   run.completed_at,c.signal_candle_time
            FROM research_scan_candidate c JOIN research_scan_run run ON run.id=c.scan_run_id
            JOIN instrument_catalogue_state s ON s.singleton_id=1 AND s.active_version=c.catalogue_version
            JOIN instrument_master i ON i.instrument_id=c.instrument_id AND i.catalogue_version=c.catalogue_version
            WHERE c.id=:id AND c.interval='ONE_DAY' AND c.exchange='NSE'
              AND run.status IN ('SUCCEEDED','PARTIAL')
              AND i.active=TRUE AND i.exchange='NSE' AND i.trading_symbol=c.trading_symbol
              AND c.data_cutoff_at IS NOT NULL
            """).param("id",candidateId).query((rs,n)->new Candidate(rs.getLong(1),rs.getLong(2),
                rs.getString(3),rs.getString(4),rs.getBigDecimal(5),rs.getBigDecimal(6),
                rs.getBigDecimal(7),rs.getTimestamp(8).toInstant(),rs.getTimestamp(9).toInstant())).list();
        if(rows.size()!=1) return false;
        Candidate c=rows.getFirst();
        Instant now=clock.instant();
        if(c.scanAt().isBefore(now.minus(Duration.ofHours(96)))
                ||!latestCompletedBar(c.candleAt(),now)
                ||c.stop().signum()<=0||c.stop().compareTo(c.entry())>=0
                ||c.target().compareTo(c.entry())<=0) return false;
        boolean longTerm="EQUITY_MULTIBAGGER".equals(authorizedRoom.get().kind());
        if(!eligibleResearchKind(authorizedRoom.get().kind(),c.strategy())
                ||(longTerm&&!smallCapScreen(c.symbol()))) return false;
        // This is a speculative small-cap breakout PAPER experiment, not a
        // prediction of a multibagger outcome or a fundamental quality rating.
        BigDecimal target=targetFor(authorizedRoom.get().kind(),c.entry(),c.target());
        if(jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_swing_paper_trade
            WHERE room_id=:room AND (candidate_id=:candidate OR
                (instrument_id=:instrument AND (exit_order_id IS NULL OR signal_candle_at=:candle))))
            """).param("room",room).param("candidate",candidateId).param("instrument",c.instrument())
            .param("candle",Timestamp.from(c.candleAt()))
            .query(Boolean.class).single()) return false;
        if(jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_paper_manual_position
              WHERE room_id=:room AND user_id=:owner AND instrument_id=:instrument AND quantity>0)
            """).param("room",room).param("owner",owner).param("instrument",c.instrument())
            .query(Boolean.class).single()) return false;
        BigDecimal price=freshPrice(c.instrument());
        if(price==null||price.compareTo(c.stop())<=0||price.compareTo(target)>=0
                ||price.subtract(c.entry()).abs().divide(c.entry(),6,RoundingMode.HALF_UP)
                    .compareTo(new BigDecimal("0.03"))>0) return false;
        // The simulator enforces its own wallet and exposure caps. A marketable limit
        // cannot select the fill price: the server uses the verified tick again.
        BigDecimal limit=marketableLimit(c.instrument(),price,true);
        var fill=orders.submit(owner,room,"mind-swing-buy-"+candidateId,c.instrument(),"BUY",1,limit);
        if(fill.fillPrice().compareTo(c.stop())<=0||fill.fillPrice().compareTo(target)>=0)
            throw new IllegalStateException("Swing protection invalid at fill");
        if(fill.fillPrice().subtract(c.entry()).abs().divide(c.entry(),6,RoundingMode.HALF_UP)
                .compareTo(new BigDecimal("0.03"))>0)
            throw new IllegalStateException("Swing fill diverged from research reference");
        jdbc.sql("""
            INSERT INTO mind_swing_paper_trade(id,user_id,room_id,room_kind,candidate_id,instrument_id,signal_candle_at,
              quantity,stop_price,target_price,entry_order_id,entry_at,exit_due_at)
            VALUES(:id,:owner,:room,:kind,:candidate,:instrument,:candle,:quantity,:stop,:target,:order,:at,:due)
            """).param("id",UUID.randomUUID()).param("owner",owner).param("room",room)
            .param("kind",authorizedRoom.get().kind())
            .param("candidate",candidateId).param("instrument",c.instrument())
            .param("candle",Timestamp.from(c.candleAt()))
            .param("quantity",fill.quantity()).param("stop",c.stop()).param("target",target)
            .param("order",fill.id()).param("at",Timestamp.from(fill.createdAt()))
            .param("due",Timestamp.from(exitDueAt(authorizedRoom.get().kind(),fill.createdAt()))).update();
        return true;
    }

    static Instant exitDueAt(String kind,Instant enteredAt) {
        // A bounded holding period complements the protective stop/target.
        return enteredAt.plus(Duration.ofDays("EQUITY_MULTIBAGGER".equals(kind)?365:
            "EQUITY_POSITIONAL".equals(kind)?45:15));
    }

    static boolean eligibleResearchKind(String kind,String strategy) {
        return !"EQUITY_MULTIBAGGER".equals(kind)
            ||"SWING_52W_HIGH_BREAKOUT_V1".equals(strategy);
    }

    static BigDecimal targetFor(String kind,BigDecimal entry,BigDecimal researchTarget) {
        return "EQUITY_MULTIBAGGER".equals(kind)?entry.multiply(new BigDecimal("2")):researchTarget;
    }

    private boolean smallCapScreen(String symbol) {
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM market_cap_latest cap
              WHERE cap.trading_symbol=:symbol AND cap.series='EQ'
                AND upper(cap.category)='LISTED'
                AND cap.report_date >= (now() AT TIME ZONE 'Asia/Kolkata')::date - 7
                AND cap.last_trade_date >= cap.report_date - 7
                AND cap.market_cap_inr BETWEEN 5000000000 AND 50000000000
                AND upper(cap.security_name) !~ '(ETF|MUTUAL FUND|REIT|INVIT|EXCHANGE TRADED FUND|INDEX FUND)')
            """).param("symbol",symbol).query(Boolean.class).single();
    }

    @Transactional
    public boolean exit(UUID owner,UUID room,UUID tradeId) {
        if(!authority(false)||!calendar.isInsideCashSession(clock.instant())) return false;
        var rows=jdbc.sql("""
            SELECT id,instrument_id,quantity,stop_price,target_price,entry_at,exit_due_at
            FROM mind_swing_paper_trade WHERE id=:id AND user_id=:owner AND room_id=:room
              AND exit_order_id IS NULL FOR UPDATE
            """).param("id",tradeId).param("owner",owner).param("room",room)
            .query((rs,n)->new OpenTrade(rs.getObject(1,UUID.class),rs.getLong(2),rs.getInt(3),
                rs.getBigDecimal(4),rs.getBigDecimal(5),rs.getTimestamp(6).toInstant(),
                rs.getTimestamp(7).toInstant())).list();
        if(rows.size()!=1) return false;
        OpenTrade trade=rows.getFirst();
        BigDecimal price=freshPrice(trade.instrument());
        if(price==null||!trade.entryAt().isBefore(clock.instant())
                ||(price.compareTo(trade.stop())>0&&price.compareTo(trade.target())<0
                    &&clock.instant().isBefore(trade.exitDueAt()))) return false;
        BigDecimal limit=marketableLimit(trade.instrument(),price,false);
        var fill=orders.submit(owner,room,"mind-swing-sell-"+tradeId,trade.instrument(),
            "SELL",trade.quantity(),limit);
        jdbc.sql("""
            UPDATE mind_swing_paper_trade SET exit_order_id=:order,exit_at=:at
            WHERE id=:id AND exit_order_id IS NULL
            """).param("order",fill.id()).param("at",Timestamp.from(fill.createdAt()))
            .param("id",tradeId).update();
        return true;
    }
}
