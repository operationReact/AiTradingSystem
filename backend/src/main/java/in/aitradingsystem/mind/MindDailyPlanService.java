package in.aitradingsystem.mind;

import in.aitradingsystem.api.MindStrategyGlossary;
import in.aitradingsystem.config.SchedulingConfig;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs {@link MindDailyPlan}: decides, at the moment Mind's equity or options forward test opens a trade,
 * whether the day's fixed PAPER amount takes it too, and closes it at that trade's own exit. It decides
 * only on new entries and earlier sessions' results, never with hindsight, and places no orders.
 */
@Service
public class MindDailyPlanService {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final int FRESH_SECONDS=20, EVIDENCE=30;
    private final JdbcClient jdbc;
    private final MindEquityForwardPaperService forward;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final String subject;
    private final boolean enabled;
    private LocalDate scoresDay;
    private Map<String,Double> scores=Map.of();

    public MindDailyPlanService(JdbcClient jdbc,MindEquityForwardPaperService forward,MarketSessionCalendar calendar,Clock clock,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String subject,
            @Value("${app.mind.daily-plan.enabled:false}") boolean enabled){
        this.jdbc=jdbc;this.forward=forward;this.calendar=calendar;this.clock=clock;this.subject=subject;this.enabled=enabled;
    }
    private record Candidate(String source,UUID id,String symbol,String strategy,String direction,Instant entry,
        double price,double stop,double target,int quantity,long value,long loss,double score){}
    private record Closed(UUID id,String symbol,String strategy,long charges,long net,Instant exit){}

    @Scheduled(fixedDelayString="${app.mind.daily-plan.poll-ms:5000}",initialDelayString="60000",scheduler=SchedulingConfig.OPTION_RECORD)
    @Transactional(timeout=10)
    public synchronized void poll(){
        if(!enabled||!calendar.isInsideFnoSession(clock.instant()))return;
        var owner=forward.owner(subject).orElse(null);
        if(owner==null)return;
        Instant now=clock.instant();
        LocalDate day=now.atZone(IST).toLocalDate();
        close(owner,day,now);
        if(!forward.paperMode())return;
        var state=state(owner,day);
        for(var c:candidates(owner,day,now)){
            Candidate sized=c;
            if("EQUITY".equals(c.source())){
                var s=MindDailyPlan.equity("LONG".equals(c.direction()),c.price(),c.stop(),c.target(),MindDailyPlan.CAPITAL-state.openValue());
                if(s==null)continue;
                sized=new Candidate(c.source(),c.id(),c.symbol(),c.strategy(),c.direction(),c.entry(),c.price(),c.stop(),c.target(),
                    s.quantity(),s.value(),s.plannedLoss(),c.score());
            }
            boolean option="OPTION".equals(sized.source());
            if(!state.allows(option,sized.value(),sized.loss())||holding(owner,day,sized.symbol())
                ||!option&&!freshStock(owner,day,sized.strategy(),state,now))continue;
            open(owner,day,sized,now);
            state=state.opened(option,sized.value(),sized.loss());
        }
    }
    private List<Candidate> candidates(UUID owner,LocalDate day,Instant now){
        var since=Timestamp.from(now.minusSeconds(FRESH_SECONDS));
        var found=new ArrayList<Candidate>(jdbc.sql("""
            SELECT b.id,b.underlying_symbol,b.strategy_id,b.created_at,b.planned_max_loss_paise,b.entry_fees_paise,
              b.locked_paise,split_part(b.exit_profile,':',4)::bigint,l.quantity,l.spread
            FROM mind_option_paper_basket b JOIN customer_trading_room r ON r.id=b.room_id AND r.user_id=b.user_id
            CROSS JOIN LATERAL (SELECT max(signed_quantity) quantity,COALESCE(sum(entry_half_spread_paise),0)::bigint spread
              FROM mind_option_paper_basket_leg WHERE basket_id=b.id) l
            WHERE b.user_id=:owner AND r.focus='INTRADAY' AND b.closed_at IS NULL AND b.created_at>=:since
              AND b.strategy_id IN ('strategy.STR-181','strategy.STR-182') AND b.underlying_symbol='NIFTY' AND b.expiry>:day
              AND b.planned_max_loss_paise IS NOT NULL AND b.exit_profile IS NOT NULL AND l.quantity>0
              AND NOT EXISTS(SELECT 1 FROM mind_daily_plan_trade t WHERE t.owner_id=b.user_id AND t.source='OPTION' AND t.source_id=b.id)
            ORDER BY b.created_at,b.id
            """).param("owner",owner).param("since",since).param("day",day).query((rs,i)->{
                // Options expiring today are left out: over 2025-26 they won 3% to 11% of the time in replay.
                long fees=rs.getLong(6),stop=rs.getLong(7)*rs.getLong(8)/10_000;
                return new Candidate("OPTION",rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),"LONG",rs.getTimestamp(4).toInstant(),
                    // The premium is all a bought option uses; the loss is its own stop plus charges and price gap both ways.
                    0,0,0,rs.getInt(9),rs.getLong(5),stop+2*fees+2*rs.getLong(10),0);
            }).list());
        var ranked=scores(owner,day);
        double typical=ranked.getOrDefault("",0d);
        jdbc.sql("""
            SELECT p.signal_id,s.trading_symbol,p.strategy_id,p.direction,p.entry_at,p.entry_price,p.stop_price,p.target_price,t0.prev_close
            FROM mind_equity_forward_paper p JOIN mind_live_research_signal s ON s.signal_id=p.signal_id
            JOIN market_last_tick t0 ON t0.instrument_id=p.instrument_id AND t0.session_date=:day
            WHERE p.owner_id=:owner AND p.exit_at IS NULL AND p.entry_at>=:since
              AND NOT EXISTS(SELECT 1 FROM mind_daily_plan_trade t WHERE t.owner_id=p.owner_id AND t.source='EQUITY' AND t.source_id=p.signal_id)
            """).param("owner",owner).param("since",since).param("day",day).query((rs,i)->MindDailyPlan.alreadyJumped(rs.getDouble(6),rs.getDouble(9))?null:new Candidate("EQUITY",rs.getObject(1,UUID.class),rs.getString(2),
                rs.getString(3),rs.getString(4),rs.getTimestamp(5).toInstant(),rs.getDouble(6),rs.getDouble(7),rs.getDouble(8),0,0,0,
                ranked.getOrDefault(rs.getString(3)+":"+rs.getString(4),typical))).list().stream()
            .filter(c->c!=null&&c.score()>=typical)
            .sorted(Comparator.comparingDouble(Candidate::score).reversed().thenComparing(Candidate::entry).thenComparing(Candidate::id))
            .forEach(found::add);
        return found;
    }
    /** Average return of each strategy and side over earlier sessions; "" holds the overall average. */
    private Map<String,Double> scores(UUID owner,LocalDate day){
        if(day.equals(scoresDay))return scores;
        var from=Timestamp.from(day.atStartOfDay(IST).toInstant());
        var result=new HashMap<String,Double>();
        jdbc.sql("""
            SELECT strategy_id||':'||direction,avg(net_pnl/entry_price),count(*),sum(net_pnl/entry_price) FROM mind_equity_forward_paper
            WHERE owner_id=:owner AND exit_at IS NOT NULL AND entry_at<:from GROUP BY 1
            """).param("owner",owner).param("from",from)
            .query((rs,i)->Map.entry(rs.getString(1),new double[]{rs.getDouble(2),rs.getInt(3),rs.getDouble(4)})).list().forEach(e->{
                result.merge("#n",e.getValue()[1],Double::sum);result.merge("#s",e.getValue()[2],Double::sum);
                if(e.getValue()[1]>=EVIDENCE)result.put(e.getKey(),e.getValue()[0]);
            });
        Double n=result.remove("#n"),sum=result.remove("#s");
        result.put("",n==null||n==0?0d:sum/n);
        scoresDay=day;scores=Map.copyOf(result);
        return scores;
    }
    /** One stock trade per strategy a day, and only one before 10:15, so early signals cannot fill every slot. */
    private boolean freshStock(UUID owner,LocalDate day,String strategy,MindDailyPlan.Day state,Instant now){
        if(state.stocks()>0&&now.atZone(IST).toLocalTime().isBefore(java.time.LocalTime.of(10,15)))return false;
        return !jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_daily_plan_trade WHERE owner_id=:owner AND session_date=:day AND source='EQUITY' AND strategy_id=:strategy)
            """).param("owner",owner).param("day",day).param("strategy",strategy).query(Boolean.class).single();
    }
    private boolean holding(UUID owner,LocalDate day,String symbol){
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_daily_plan_trade WHERE owner_id=:owner AND session_date=:day AND symbol=:symbol AND exit_at IS NULL)
            """).param("owner",owner).param("day",day).param("symbol",symbol).query(Boolean.class).single();
    }
    private void open(UUID owner,LocalDate day,Candidate c,Instant now){
        UUID id=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO mind_daily_plan_trade(id,owner_id,session_date,source,source_id,symbol,strategy_id,direction,quantity,
                entry_at,value_paise,planned_loss_paise)
            VALUES(:id,:owner,:day,:source,:sourceId,:symbol,:strategy,:direction,:quantity,:entry,:value,:loss)
            """).param("id",id).param("owner",owner).param("day",day).param("source",c.source()).param("sourceId",c.id())
            .param("symbol",c.symbol()).param("strategy",c.strategy()).param("direction",c.direction()).param("quantity",c.quantity())
            .param("entry",Timestamp.from(c.entry())).param("value",c.value()).param("loss",c.loss()).update();
        String what="OPTION".equals(c.source())?"Bought a "+c.symbol()+(c.strategy().endsWith("181")?" call":" put"):("LONG".equals(c.direction())?"Bought ":"Sold ")+c.quantity()+" "+c.symbol().replaceFirst("-EQ$","");
        notice(owner,"plan-open:"+id,"Daily plan: trade opened",what+" using "+rupees(c.value())+". Reason: "+name(c.strategy())
            +". Planned loss if wrong: "+rupees(c.loss())+". Paper money.",c.symbol(),now);
    }
    private void close(UUID owner,LocalDate day,Instant now){
        var closed=new ArrayList<Closed>(jdbc.sql("""
            SELECT t.id,t.symbol,t.strategy_id,t.direction,t.quantity,p.entry_price,p.exit_price,p.exit_at
            FROM mind_daily_plan_trade t JOIN mind_equity_forward_paper p ON p.owner_id=t.owner_id AND p.signal_id=t.source_id
            WHERE t.owner_id=:owner AND t.source='EQUITY' AND t.exit_at IS NULL AND p.exit_at IS NOT NULL ORDER BY p.exit_at,t.id
            """).param("owner",owner).query((rs,i)->{
                boolean longSide="LONG".equals(rs.getString(4));
                double entry=rs.getDouble(6)*100*rs.getInt(5),exit=rs.getDouble(7)*100*rs.getInt(5);
                long charges=MindDailyPlan.charges(longSide,entry,exit);
                return new Closed(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),charges,
                    Math.round(longSide?exit-entry:entry-exit)-charges,rs.getTimestamp(8).toInstant());
            }).list());
        closed.addAll(jdbc.sql("""
            SELECT t.id,t.symbol,t.strategy_id,b.entry_fees_paise+b.exit_fees_paise,b.realized_pnl_paise,b.closed_at
            FROM mind_daily_plan_trade t JOIN mind_option_paper_basket b ON b.user_id=t.owner_id AND b.id=t.source_id
            WHERE t.owner_id=:owner AND t.source='OPTION' AND t.exit_at IS NULL AND b.closed_at IS NOT NULL ORDER BY b.closed_at,t.id
            """).param("owner",owner).query((rs,i)->new Closed(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getLong(4),rs.getLong(5),rs.getTimestamp(6).toInstant())).list());
        for(var c:closed){
            jdbc.sql("""
                UPDATE mind_daily_plan_trade SET exit_at=:exit,charges_paise=:charges,net_pnl_paise=:net WHERE id=:id AND exit_at IS NULL
                """).param("exit",Timestamp.from(c.exit())).param("charges",c.charges()).param("net",c.net()).param("id",c.id()).update();
            notice(owner,"plan-close:"+c.id(),"Daily plan: trade closed",c.symbol().replaceFirst("-EQ$","")+": "+rupees(c.net())
                +" after charges. Today so far: "+result(state(owner,day).realized())+". Paper money.",c.symbol(),now);
        }
    }
    MindDailyPlan.Day state(UUID owner,LocalDate day){
        long realized=0,peak=0,value=0,risk=0;int options=0,stocks=0;
        for(var t:jdbc.sql("""
            SELECT net_pnl_paise,value_paise,planned_loss_paise,source FROM mind_daily_plan_trade
            WHERE owner_id=:owner AND session_date=:day ORDER BY exit_at NULLS LAST,id
            """).param("owner",owner).param("day",day)
            .query((rs,i)->new Object[]{rs.getObject(1),rs.getLong(2),rs.getLong(3),rs.getString(4)}).list()){
            if("OPTION".equals(t[3]))options++;else stocks++;
            if(t[0]==null){value+=(Long)t[1];risk+=(Long)t[2];}
            else{realized+=((Number)t[0]).longValue();peak=Math.max(peak,realized);}
        }
        return new MindDailyPlan.Day(realized,peak,value,risk,options,stocks);
    }

    /** Repeats through the evening so a restart cannot lose the day's result; written once per session. */
    @Scheduled(cron="30 0/15 16-20 * * MON-FRI",zone="Asia/Kolkata",scheduler=SchedulingConfig.OPTION_RECORD)
    @Transactional(timeout=10)
    public synchronized void finishDay(){
        Instant now=clock.instant();
        LocalDate day=now.atZone(IST).toLocalDate();
        if(!enabled||!calendar.isTradingDay(day)||calendar.isInsideFnoSession(now))return;
        var owner=forward.owner(subject).orElse(null);
        if(owner==null)return;
        close(owner,day,now);
        record Total(LocalDate day,long net,long charges,int trades,int won,int open){}
        var days=jdbc.sql("""
            SELECT session_date,COALESCE(sum(net_pnl_paise),0),COALESCE(sum(charges_paise),0),count(*),
              count(*) FILTER(WHERE net_pnl_paise>0),count(*) FILTER(WHERE exit_at IS NULL)
            FROM mind_daily_plan_trade WHERE owner_id=:owner GROUP BY 1 ORDER BY 1
            """).param("owner",owner).query((rs,i)->new Total(rs.getObject(1,LocalDate.class),rs.getLong(2),rs.getLong(3),
                rs.getInt(4),rs.getInt(5),rs.getInt(6))).list();
        var today=days.stream().filter(d->d.day().equals(day)).findFirst().orElse(new Total(day,0,0,0,0,0));
        var out=new ArrayList<String>();
        if(today.trades()==0)out.add("No trade today met the rules, so the "+rupees(MindDailyPlan.CAPITAL)+" was not used.");
        else{
            out.add("Result: "+result(today.net())+" on "+rupees(MindDailyPlan.CAPITAL)+", after charges of "+rupees(today.charges())+".");
            out.add(today.trades()+(today.trades()==1?" trade, ":" trades, ")+today.won()+" profitable.");
            if(today.open()>0)out.add(today.open()+" still open and not counted yet.");
        }
        out.add("Benchmark: "+result(MindDailyPlan.BENCHMARK)+". "+(today.net()>=MindDailyPlan.BENCHMARK?"Reached today.":"Not reached today."));
        if(!days.isEmpty())out.add("Since the start: "+rupees(days.stream().mapToLong(Total::net).sum())+" over "+days.size()
            +(days.size()==1?" day":" days")+" with trades. Profitable days: "+days.stream().filter(d->d.net()>0).count()
            +". Benchmark reached: "+days.stream().filter(d->d.net()>=MindDailyPlan.BENCHMARK).count()+".");
        out.add("Paper money.");
        notice(owner,"plan-day:"+day,"Your "+rupees(MindDailyPlan.CAPITAL)+" today",String.join("\n\n",out),null,now);
    }
    private void notice(UUID owner,String key,String title,String message,String symbol,Instant now){
        jdbc.sql("""
            INSERT INTO customer_notification(user_id,dedupe_key,engine,kind,title,message,occurred_at,symbol)
            VALUES(:owner,:key,'SYSTEM','DAILY',:title,:message,:now,:symbol) ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("owner",owner).param("key",key).param("title",title).param("message",message)
            .param("now",Timestamp.from(now)).param("symbol",symbol,java.sql.Types.VARCHAR).update();
    }
    private static String name(String strategy){return MindStrategyGlossary.of(strategy).name();}
    static String result(long paise){
        return rupees(paise)+" ("+(paise>0?"+":"")+String.format(Locale.ROOT,"%.1f",paise*100.0/MindDailyPlan.CAPITAL)+"%)";
    }
    private static String rupees(long paise){
        return Rupees.of(paise);
    }
}
