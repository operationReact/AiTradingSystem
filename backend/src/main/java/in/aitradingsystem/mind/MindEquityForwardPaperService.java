package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.scanner.MindLiveRuntime;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Experimental independent one-share simulations, not a funded wallet or an order route. */
@Service
public class MindEquityForwardPaperService {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    /** Slippage allowance on each fill. */
    private static final BigDecimal COST=new BigDecimal("0.0005");
    /** Upstox intraday brokerage, taxes and exchange charges as a share of a Rs 50,000 order (Dec 2026 rates). */
    private static final BigDecimal BUY_CHARGE=new BigDecimal("0.00054"),SELL_CHARGE=new BigDecimal("0.00076");
    private static final BigDecimal MAX_DIVERGENCE=new BigDecimal("0.03");
    private static final int MAX_OPEN=1500,MAX_PER_STRATEGY=20,MAX_ENTRIES=100;
    private final JdbcTemplate jdbc;
    private final MindLiveRuntime runtime;
    private final GoldenSourceRightsRepository rights;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    public MindEquityForwardPaperService(JdbcTemplate jdbc,MindLiveRuntime runtime,
            GoldenSourceRightsRepository rights,MarketSessionCalendar calendar,Clock clock){
        this.jdbc=jdbc;this.runtime=runtime;this.rights=rights;this.calendar=calendar;this.clock=clock;
    }
    record Signal(UUID id,long instrument,String strategy,String direction,String provider,
            UUID catalogue,String revision,Instant recorded,BigDecimal reference,BigDecimal stop,BigDecimal target){}
    record Open(UUID signal,long instrument,String strategy,String direction,String provider,
            UUID catalogue,Instant entry,Instant tick,BigDecimal price,BigDecimal fee,BigDecimal stop,BigDecimal target){}
    public record Pass(int entries,int exits,int open,boolean liveMoney){}
    public Optional<UUID> owner(String subject){
        if(subject==null||subject.isBlank())return Optional.empty();
        var owners=jdbc.query("""
            SELECT DISTINCT u.id FROM app_user u JOIN app_auth_identity i ON i.user_id=u.id
            WHERE u.status='ACTIVE' AND u.role='CUSTOMER' AND i.provider='cognito' AND i.subject=? LIMIT 2
            """,(rs,n)->rs.getObject(1,UUID.class),subject);
        return owners.size()==1?Optional.of(owners.getFirst()):Optional.empty();
    }
    public boolean paperMode(){
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM trading_execution_mode WHERE id=1 AND active_mode='PAPER')
            """,Boolean.class));
    }
    @Transactional(timeout=10)
    public Pass poll(String ownerSubject){
        var selected=owner(ownerSubject);
        if(selected.isEmpty()||!Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT pg_try_advisory_xact_lock(17520261217)",Boolean.class)))return new Pass(0,0,0,false);
        UUID owner=selected.get();
        Instant now=clock.instant();
        if(!calendar.isInsideCashSession(now))return new Pass(0,0,0,false);
        var mode=jdbc.query("SELECT active_mode FROM trading_execution_mode WHERE id=1 FOR SHARE",
                (rs,n)->rs.getString(1));
        if(!mode.equals(List.of("PAPER")))return new Pass(0,0,0,false);
        var quotes=runtime.forwardQuotes();
        String provider=quotes.provider();
        if(provider==null||quotes.startedAt()==null||!permitted(provider,now))return new Pass(0,0,0,false);
        var open=jdbc.query("""
            SELECT signal_id,instrument_id,strategy_id,direction,provider,catalogue_version,
                entry_at,entry_tick_at,entry_price,entry_fee,stop_price,target_price
            FROM mind_equity_forward_paper WHERE owner_id=? AND exit_at IS NULL
            ORDER BY entry_at LIMIT 1501 FOR UPDATE
            """,(rs,n)->new Open(rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getObject(6,UUID.class),rs.getTimestamp(7).toInstant(),
                rs.getTimestamp(8).toInstant(),rs.getBigDecimal(9),rs.getBigDecimal(10),
                rs.getBigDecimal(11),rs.getBigDecimal(12)),owner);
        if(open.size()>MAX_OPEN)throw new IllegalStateException("Forward ledger cap exceeded");
        Instant close=calendar.session(now.atZone(IST).toLocalDate()).close().toInstant();
        int exits=0,entries=0;
        var counts=new HashMap<String,Integer>();
        for(var t:open){
            var q=quote(quotes,t.instrument(),t.provider(),t.catalogue(),now,t.tick());
            String reason=q==null?null:exitReason(t.direction(),q.price(),t.stop(),t.target(),t.entry(),now,close);
            if(reason==null){counts.merge(t.strategy(),1,Integer::sum);continue;}
            BigDecimal price=fill(q.price(),t.direction(),false),fee=fee(price,!"LONG".equals(t.direction()));
            BigDecimal net=("LONG".equals(t.direction())?price.subtract(t.price()):t.price().subtract(price))
                .subtract(t.fee()).subtract(fee);
            int changed=jdbc.update("""
                UPDATE mind_equity_forward_paper SET exit_at=?,exit_tick_at=?,exit_price=?,exit_fee=?,net_pnl=?,exit_reason=?
                WHERE owner_id=? AND signal_id=? AND exit_at IS NULL
                """,Timestamp.from(now),Timestamp.from(q.tradedAt()),price,fee,net,reason,owner,t.signal());
            if(changed!=1)throw new IllegalStateException("Forward exit mismatch");
            exits++;
        }
        int active=open.size()-exits;
        var halted=jdbc.query("SELECT new_orders_halted FROM trading_control WHERE id=1 FOR SHARE",
                (rs,n)->rs.getBoolean(1));
        if(active>=MAX_OPEN||!halted.equals(List.of(false))||!now.isBefore(close.minusSeconds(1800))){
            if(!permitted(provider,clock.instant()))throw new IllegalStateException("Forward source rights changed");
            return new Pass(0,exits,active,false);
        }
        var candidates=jdbc.query("""
            SELECT s.signal_id,s.instrument_id,s.strategy_id,s.direction,s.data_provider,s.catalogue_version,
                s.evaluator_revision,s.recorded_at,s.reference_price,s.invalidation_price,s.target_price
            FROM mind_live_research_signal s
            WHERE s.data_provider=? AND s.decision_posture='RESEARCH_ONLY' AND s.exchange='NSE'
                AND s.evaluated_at<=? AND s.recorded_at<=? AND s.expires_at>?
                AND s.recorded_at>=? AND s.recorded_at>=? AND s.recorded_at>=s.evaluated_at AND s.evaluator_revision~'^[a-f0-9]{40}$'
                AND NOT EXISTS(SELECT 1 FROM mind_equity_forward_paper p WHERE p.owner_id=? AND p.signal_id=s.signal_id)
                AND NOT EXISTS(SELECT 1 FROM mind_equity_forward_paper p WHERE p.owner_id=? AND p.strategy_id=s.strategy_id
                    AND p.instrument_id=s.instrument_id AND p.exit_at IS NULL)
            ORDER BY s.recorded_at,s.signal_id LIMIT 500
            """,(rs,n)->new Signal(rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getObject(6,UUID.class),rs.getString(7),rs.getTimestamp(8).toInstant(),
                rs.getBigDecimal(9),rs.getBigDecimal(10),rs.getBigDecimal(11)),
                provider,Timestamp.from(now),Timestamp.from(now),Timestamp.from(now),
                Timestamp.from(now.minusSeconds(300)),Timestamp.from(quotes.startedAt()),owner,owner);
        for(var s:candidates){
            if(entries>=MAX_ENTRIES||active>=MAX_OPEN)break;
            if(counts.getOrDefault(s.strategy(),0)>=MAX_PER_STRATEGY)continue;
            var q=quote(quotes,s.instrument(),s.provider(),s.catalogue(),now,s.recorded());
            if(q==null||q.price().subtract(s.reference()).abs().compareTo(s.reference().multiply(MAX_DIVERGENCE))>0)continue;
            BigDecimal price=fill(q.price(),s.direction(),true);
            if(!protectedEntry(s.direction(),price,s.stop(),s.target()))continue;
            int changed=jdbc.update("""
                INSERT INTO mind_equity_forward_paper(owner_id,signal_id,instrument_id,strategy_id,direction,
                    provider,catalogue_version,evaluator_revision,entry_at,entry_tick_at,entry_price,entry_fee,stop_price,target_price)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,owner,s.id(),s.instrument(),s.strategy(),s.direction(),provider,s.catalogue(),s.revision(),
                Timestamp.from(now),Timestamp.from(q.tradedAt()),price,fee(price,"LONG".equals(s.direction())),s.stop(),s.target());
            if(changed==1){entries++;active++;counts.merge(s.strategy(),1,Integer::sum);}
        }
        if(!permitted(provider,clock.instant()))throw new IllegalStateException("Forward source rights changed");
        return new Pass(entries,exits,active,false);
    }
    private boolean permitted(String provider,Instant now){
        return rights.isPermitted(provider,"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            &&rights.isPermitted(provider,"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now);
    }
    private static MindEquityDataSource.Tick quote(MindLiveRuntime.ForwardQuotes quotes,long id,
            String provider,UUID catalogue,Instant now,Instant after){
        if(!provider.equals(quotes.provider())||!catalogue.equals(quotes.catalogue().get(id)))return null;
        var q=quotes.ticks().get(id);
        if(q==null||q.tradedAt()==null||q.receivedAt()==null||q.price()==null||q.price().signum()<=0
                ||!q.tradedAt().isAfter(after)||q.receivedAt().isAfter(now)
                ||q.tradedAt().isBefore(now.minusSeconds(15))||q.tradedAt().isAfter(now)
                ||!q.tradedAt().atZone(IST).toLocalDate().equals(now.atZone(IST).toLocalDate()))return null;
        return q;
    }
    static BigDecimal fill(BigDecimal tick,String direction,boolean entry){
        boolean buy="LONG".equals(direction)==entry;
        return tick.multiply(buy?BigDecimal.ONE.add(COST):BigDecimal.ONE.subtract(COST))
            .setScale(6,buy?RoundingMode.CEILING:RoundingMode.FLOOR);
    }
    static BigDecimal fee(BigDecimal price,boolean buy){return price.multiply(buy?BUY_CHARGE:SELL_CHARGE).setScale(6,RoundingMode.CEILING);}
    static boolean protectedEntry(String direction,BigDecimal price,BigDecimal stop,BigDecimal target){
        return "LONG".equals(direction)?stop.compareTo(price)<0&&target.compareTo(price)>0:
            "SHORT".equals(direction)&&stop.compareTo(price)>0&&target.compareTo(price)<0;
    }
    static String exitReason(String direction,BigDecimal tick,BigDecimal stop,BigDecimal target,
            Instant entry,Instant now,Instant close){
        if(!entry.atZone(IST).toLocalDate().equals(now.atZone(IST).toLocalDate()))return "RESTART_EXIT";
        boolean longSide="LONG".equals(direction);
        if(longSide?tick.compareTo(stop)<=0:tick.compareTo(stop)>=0)return "STOP";
        if(longSide?tick.compareTo(target)>=0:tick.compareTo(target)<=0)return "TARGET";
        return !now.isBefore(close.minusSeconds(900))?"SESSION_EXIT":null;
    }
}
