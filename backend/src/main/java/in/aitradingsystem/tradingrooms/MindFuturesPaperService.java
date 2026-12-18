package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import in.aitradingsystem.provider.upstox.UpstoxFuturesInstrumentMaster.FuturesContract;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Isolated long-only NIFTY futures PAPER ledger; no broker order client. */
@Service
@ConditionalOnProperty(name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},
    havingValue="true")
public class MindFuturesPaperService {
    static final String NIFTY="NSE_INDEX|Nifty 50";
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final JdbcClient jdbc;
    private final FnoFuturesContractRegistry contracts;
    private final UpstoxFnoV3LiveFeedService feed;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final String ownerId;
    private final boolean rightsVerified;

    public MindFuturesPaperService(JdbcClient jdbc,FnoFuturesContractRegistry contracts,
            UpstoxFnoV3LiveFeedService feed,MarketSessionCalendar calendar,Clock clock,
            @Value("${minttick.owner-feed.user-id:}") String ownerId,
            @Value("${minttick.upstox-fno.paper-usage-rights-verified:false}") boolean rightsVerified) {
        this.jdbc=jdbc;this.contracts=contracts;this.feed=feed;this.calendar=calendar;
        this.clock=clock;this.ownerId=ownerId;this.rightsVerified=rightsVerified;
    }

    record Room(UUID owner,UUID id,String kind) {}
    record Wallet(long initial,long cash,boolean halted) {}
    record Position(UUID id,String key,LocalDate expiry,int lotSize,BigDecimal entry,
            BigDecimal stop,BigDecimal target,long margin,long entryFee) {}
    public record History(UUID id,String instrumentKey,LocalDate expiry,int lotSize,
            BigDecimal entryPrice,BigDecimal stopPrice,BigDecimal targetPrice,
            Instant entryExchangeAt,BigDecimal exitPrice,Instant exitExchangeAt,
            Long realizedPnlPaise,boolean open) {}

    public List<History> history(UUID owner,UUID room) {
        if(owner==null||room==null) return List.of();
        if(!jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_trading_room
                WHERE id=:room AND user_id=:owner AND mode='PAPER'
                  AND room_kind IN ('FUTURES_INTRADAY','FUTURES_POSITIONAL'))
            """).param("room",room).param("owner",owner).query(Boolean.class).single())
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND,"Futures PAPER room unavailable");
        return jdbc.sql("""
            SELECT id,instrument_key,expiry,lot_size,entry_price,stop_price,target_price,
              entry_exchange_at,exit_price,exit_exchange_at,realized_pnl_paise,exit_at
            FROM mind_futures_paper_position WHERE room_id=:room AND user_id=:owner
            ORDER BY entry_at DESC,id DESC LIMIT 100
            """).param("room",room).param("owner",owner)
            .query((rs,n)->new History(rs.getObject(1,UUID.class),rs.getString(2),
                rs.getDate(3).toLocalDate(),rs.getInt(4),rs.getBigDecimal(5),
                rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getTimestamp(8).toInstant(),
                rs.getBigDecimal(9),rs.getTimestamp(10)==null?null:rs.getTimestamp(10).toInstant(),
                (Long)rs.getObject(11),rs.getTimestamp(12)==null)).list();
    }

    public List<Room> rooms() {
        UUID owner;
        try {owner=UUID.fromString(ownerId);} catch(RuntimeException invalid) {return List.of();}
        return jdbc.sql("""
            SELECT r.user_id,r.id,r.room_kind FROM customer_trading_room r
            JOIN customer_paper_account a ON a.room_id=r.id AND a.user_id=r.user_id
            JOIN app_user u ON u.id=r.user_id
            WHERE r.user_id=:owner AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
              AND r.room_kind IN ('FUTURES_INTRADAY','FUTURES_POSITIONAL')
              AND r.name=CASE r.room_kind
                WHEN 'FUTURES_INTRADAY' THEN 'Mind Auto · Futures Intraday · PAPER'
                ELSE 'Mind Auto · Futures Positional · PAPER' END
              AND u.status='ACTIVE' AND u.role='CUSTOMER'
            """).param("owner",owner)
            .query((rs,n)->new Room(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3)))
            .list();
    }

    /** Only the existing research evaluator's verified upward breakout may enter. */
    static boolean upwardCandidate(FnoFuturesResearchService.StrategyStatus status) {
        return status!=null && FnoFuturesMomentumV1.STRATEGY_ID.equals(status.strategyId())
            && "RESEARCH_CANDIDATE".equals(status.status())
            && "FUT_MOM_UPWARD_BREAKOUT_OBSERVED".equals(status.reasonCode());
    }

    private boolean mode(boolean entry) {
        String state=jdbc.sql("SELECT active_mode||':'||order_execution_mode FROM trading_execution_mode WHERE id=1 FOR SHARE")
            .query(String.class).optional().orElse("");
        if(entry && !"PAPER:AUTOMATED".equals(state)) return false;
        if(!entry && !("PAPER:AUTOMATED".equals(state)||"PAPER:MANUAL".equals(state))) return false;
        return !entry || !jdbc.sql("SELECT new_orders_halted FROM trading_control WHERE id=1 FOR SHARE")
            .query(Boolean.class).optional().orElse(true);
    }

    private FuturesContract listed(Instant now) {
        var state=contracts.status();
        if(state==null||!"LOADED".equals(state.state())||state.fetchedAt()==null
                ||state.fetchedAt().isAfter(now)
                ||Duration.between(state.fetchedAt(),now).compareTo(Duration.ofHours(36))>0) return null;
        LocalDate today=now.atZone(IST).toLocalDate();
        var pair=contracts.nearFar(NIFTY,today);
        if(pair.isEmpty()) return null;
        FuturesContract chosen=pair.get().near().expiry().isBefore(today.plusDays(7))
            ?pair.get().far():pair.get().near();
        return chosen.expiry().isAfter(today)&&chosen.lotSize()>0?chosen:null;
    }

    private UpstoxFnoV3LiveFeedService.PaperQuote quote(String key,Instant now) {
        var q=feed.eligiblePaperQuote(key).orElse(null);
        if(q==null||!key.equals(q.instrumentKey())||q.bid()==null||q.ask()==null
                ||q.bid().signum()<=0||q.ask().compareTo(q.bid())<0
                ||q.exchangeAt()==null||q.observedAt()==null
                ||q.exchangeAt().isAfter(now.plusSeconds(2))||q.observedAt().isAfter(now.plusSeconds(2))
                ||Duration.between(q.exchangeAt(),now).compareTo(Duration.ofSeconds(15))>0
                ||Duration.between(q.observedAt(),now).compareTo(Duration.ofSeconds(15))>0
                ||q.ask().subtract(q.bid()).divide(q.bid(),6,RoundingMode.HALF_UP)
                    .compareTo(new BigDecimal("0.01"))>0
                ||!calendar.isInsideFnoSession(q.exchangeAt())) return null;
        return q;
    }

    static long paise(BigDecimal amount) {
        return amount.multiply(new BigDecimal("100")).setScale(0,RoundingMode.HALF_UP).longValueExact();
    }
    static long margin(BigDecimal price,int lot) {
        return paise(price.multiply(BigDecimal.valueOf(lot)).multiply(new BigDecimal("0.25")));
    }
    static long fee(BigDecimal price,int lot) {
        return Math.max(100L,paise(price.multiply(BigDecimal.valueOf(lot))
            .multiply(new BigDecimal("0.001"))));
    }

    @Transactional
    public boolean enter(Room room) {
        Instant now=clock.instant();
        if(!rightsVerified||!mode(true)||!calendar.isInsideFnoSession(now)
                ||!rooms().contains(room)||!now.atZone(IST).toLocalTime().isBefore(LocalTime.of(15,0)))
            return false;
        FuturesContract contract=listed(now);
        if(contract==null) return false;
        var q=quote(contract.instrumentKey(),now);
        if(q==null) return false;
        var wallet=jdbc.sql("""
            SELECT a.initial_cash_paise,a.available_cash_paise,a.halted
            FROM customer_paper_account a JOIN customer_trading_room r
              ON r.id=a.room_id AND r.user_id=a.user_id
            WHERE a.room_id=:room AND a.user_id=:owner AND r.mode='PAPER'
              AND r.status='PAPER_FUNDED' AND r.room_kind=:kind FOR UPDATE OF a
            """).param("room",room.id()).param("owner",room.owner()).param("kind",room.kind())
            .query((rs,n)->new Wallet(rs.getLong(1),rs.getLong(2),rs.getBoolean(3)))
            .optional().orElse(null);
        if(wallet==null||wallet.halted()) return false;
        LocalDate session=now.atZone(IST).toLocalDate();
        if(jdbc.sql("SELECT EXISTS(SELECT 1 FROM mind_futures_paper_position WHERE room_id=:room AND signal_session=:day)")
            .param("room",room.id()).param("day",session).query(Boolean.class).single()) return false;
        long reserve=margin(q.ask(),contract.lotSize());
        long entryFee=fee(q.ask(),contract.lotSize());
        if(reserve+entryFee>wallet.cash()||reserve>wallet.initial()/2) return false;
        BigDecimal stop=q.ask().multiply(new BigDecimal("0.985"));
        BigDecimal target=q.ask().multiply(new BigDecimal("1.03"));
        int debited=jdbc.sql("""
            UPDATE customer_paper_account SET available_cash_paise=available_cash_paise-:cost,
              ledger_version=ledger_version+1,updated_at=now()
            WHERE room_id=:room AND user_id=:owner AND available_cash_paise>=:cost AND halted=FALSE
            """).param("cost",reserve+entryFee).param("room",room.id()).param("owner",room.owner()).update();
        if(debited!=1) throw new IllegalStateException("Futures PAPER cash changed");
        jdbc.sql("""
            INSERT INTO mind_futures_paper_position(id,user_id,room_id,instrument_key,signal_session,
              expiry,lot_size,entry_price,margin_paise,entry_fee_paise,stop_price,target_price,entry_exchange_at)
            VALUES(:id,:owner,:room,:key,:day,:expiry,:lot,:price,:margin,:fee,:stop,:target,:exchange)
            """).param("id",UUID.randomUUID()).param("owner",room.owner()).param("room",room.id())
            .param("key",contract.instrumentKey()).param("day",session).param("expiry",contract.expiry())
            .param("lot",contract.lotSize()).param("price",q.ask()).param("margin",reserve)
            .param("fee",entryFee).param("stop",stop).param("target",target)
            .param("exchange",Timestamp.from(q.exchangeAt())).update();
        return true;
    }

    @Transactional
    public boolean exit(Room room) {
        Instant now=clock.instant();
        if(!rightsVerified||!mode(false)||!calendar.isInsideFnoSession(now)) return false;
        var rows=jdbc.sql("""
            SELECT p.id,p.instrument_key,p.expiry,p.lot_size,p.entry_price,p.stop_price,p.target_price,
                   p.margin_paise,p.entry_fee_paise
            FROM mind_futures_paper_position p JOIN customer_trading_room r
              ON r.id=p.room_id AND r.user_id=p.user_id
            WHERE p.room_id=:room AND p.user_id=:owner AND r.mode='PAPER'
              AND r.room_kind=:kind
              AND exit_at IS NULL FOR UPDATE
            """).param("room",room.id()).param("owner",room.owner()).param("kind",room.kind())
            .query((rs,n)->new Position(rs.getObject(1,UUID.class),rs.getString(2),
                rs.getDate(3).toLocalDate(),rs.getInt(4),rs.getBigDecimal(5),
                rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getLong(8),rs.getLong(9))).list();
        if(rows.size()!=1) return false;
        Position p=rows.getFirst();
        var q=quote(p.key(),now);
        if(q==null) return false;
        boolean intraday="FUTURES_INTRADAY".equals(room.kind());
        boolean due=intraday&& !now.atZone(IST).toLocalTime().isBefore(LocalTime.of(15,20));
        if(!due&&now.atZone(IST).toLocalDate().isBefore(p.expiry().minusDays(2))
                &&q.bid().compareTo(p.stop())>0&&q.bid().compareTo(p.target())<0) return false;
        long exitFee=fee(q.bid(),p.lotSize());
        long pricePnl=paise(q.bid().subtract(p.entry()).multiply(BigDecimal.valueOf(p.lotSize())));
        long returned=Math.max(0L,Math.addExact(p.margin(),Math.subtractExact(pricePnl,exitFee)));
        // Entry fee was debited on entry; realized P&L includes both fees.
        // Loss cannot exceed the posted virtual margin plus that entry fee.
        long pnl=Math.subtractExact(Math.subtractExact(returned,p.margin()),p.entryFee());
        int changed=jdbc.sql("""
            UPDATE customer_paper_account SET available_cash_paise=available_cash_paise+:returned,
              realized_pnl_paise=realized_pnl_paise+:pnl,
              ledger_version=ledger_version+1,updated_at=now()
            WHERE room_id=:room AND user_id=:owner
            """).param("returned",returned).param("pnl",pnl)
            .param("room",room.id()).param("owner",room.owner()).update();
        if(changed!=1) throw new IllegalStateException("Futures PAPER wallet missing");
        jdbc.sql("""
            UPDATE mind_futures_paper_position SET exit_price=:price,exit_exchange_at=:exchange,
              exit_at=now(),exit_fee_paise=:fee,realized_pnl_paise=:pnl
            WHERE id=:id AND exit_at IS NULL
            """).param("price",q.bid()).param("exchange",Timestamp.from(q.exchangeAt()))
            .param("fee",exitFee).param("pnl",pnl).param("id",p.id()).update();
        return true;
    }
}
