package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.api.MindStrategyGlossary;
import in.aitradingsystem.config.SchedulingConfig;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * After each F&O session, explains the options PAPER results in plain words: result, trading cost, best
 * and worst setup, how trades ended, what was skipped and what the outcome gate will hold back next.
 * It reports recorded facts only and never changes a rule, a trade or a setup itself.
 */
@Service
public class MindOptionDailyReview {
    private static final Logger LOG=LoggerFactory.getLogger(MindOptionDailyReview.class);
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    static final String TITLE="What Mind learned today";
    private final JdbcClient jdbc;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    public MindOptionDailyReview(JdbcClient jdbc,MarketSessionCalendar calendar,Clock clock){
        this.jdbc=jdbc;this.calendar=calendar;this.clock=clock;
    }
    record Setup(String strategy,String underlying,String symbol,String regime){
        String words(){
            return MindStrategyGlossary.of(strategy.replaceFirst("^strategy\\.","")).name()+" on "+symbol+" in "+market(regime);
        }
    }
    record Trade(Setup setup,long pnl,long cost,String exit){}
    private record Room(UUID owner,UUID id,String engine){}

    /** Repeats through the evening so a restart cannot lose the review; each room gets one per session. */
    @Scheduled(cron="0 5/15 16-20 * * MON-FRI",zone="Asia/Kolkata",scheduler=SchedulingConfig.OPTION_RECORD)
    public void review(){
        Instant now=clock.instant();
        LocalDate day=now.atZone(IST).toLocalDate();
        if(!calendar.isTradingDay(day)||calendar.isInsideFnoSession(now))return;
        var from=Timestamp.from(day.atStartOfDay(IST).toInstant());
        for(var room:rooms(day,from)){
            try{write(room,day,from,now);}
            catch(RuntimeException failure){LOG.warn("Options daily review not written: {}",failure.getClass().getSimpleName());}
        }
    }
    private static String key(UUID room,LocalDate day){return "option-review:"+room+":"+day;}

    private List<Room> rooms(LocalDate day,Timestamp from){
        return jdbc.sql("""
            SELECT r.user_id,r.id,CASE r.focus WHEN 'INTRADAY' THEN 'OPTIONS_INTRADAY' ELSE 'OPTIONS_POSITIONAL' END
            FROM customer_trading_room r WHERE r.mode='PAPER' AND r.market_scope='FNO'
              AND (EXISTS(SELECT 1 FROM mind_option_paper_basket b WHERE b.room_id=r.id AND b.closed_at>=:from)
                OR EXISTS(SELECT 1 FROM mind_option_forward_attempt a WHERE a.room_id=r.id AND a.attempted_at>=:from))
              AND NOT EXISTS(SELECT 1 FROM customer_notification n WHERE n.user_id=r.user_id
                AND n.dedupe_key='option-review:'||r.id||':'||:day)
            """).param("from",from).param("day",day.toString())
            .query((rs,i)->new Room(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3))).list();
    }
    private void write(Room room,LocalDate day,Timestamp from,Instant now){
        var trades=jdbc.sql("""
            SELECT b.strategy_id,b.underlying_key,b.underlying_symbol,b.entry_regime,b.realized_pnl_paise,
              b.entry_fees_paise+COALESCE(b.exit_fees_paise,0)+COALESCE(b.adjustment_fees_paise,0)
                +COALESCE((SELECT SUM(COALESCE(l.entry_half_spread_paise,0)+COALESCE(l.exit_half_spread_paise,0))
                           FROM mind_option_paper_basket_leg l WHERE l.basket_id=b.id),0),b.monitor_reason
            FROM mind_option_paper_basket b WHERE b.room_id=:room AND b.user_id=:owner AND b.closed_at>=:from
              AND b.realized_pnl_paise IS NOT NULL ORDER BY b.closed_at,b.id
            """).param("room",room.id()).param("owner",room.owner()).param("from",from)
            .query((rs,i)->new Trade(new Setup(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                rs.getLong(5),rs.getLong(6),rs.getString(7))).list();
        var skipped=new LinkedHashMap<String,Integer>();
        jdbc.sql("""
            SELECT reason,count(*) FROM mind_option_forward_attempt WHERE room_id=:room AND user_id=:owner
              AND attempted_at>=:from AND basket_id IS NULL GROUP BY reason ORDER BY 2 DESC,1
            """).param("room",room.id()).param("owner",room.owner()).param("from",from)
            .query((rs,i)->Map.entry(rs.getString(1),rs.getInt(2))).list().forEach(e->skipped.put(e.getKey(),e.getValue()));
        var held=new ArrayList<Setup>();
        for(var setup:jdbc.sql("""
            SELECT DISTINCT strategy_id,underlying_key,underlying_symbol,entry_regime FROM mind_option_paper_basket
            WHERE room_id=:room AND user_id=:owner AND closed_at IS NOT NULL AND entry_regime IS NOT NULL
              AND underlying_key IS NOT NULL ORDER BY 1,2,4
            """).param("room",room.id()).param("owner",room.owner())
            .query((rs,i)->new Setup(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4))).list())
            if(MindOptionOutcomeGate.losing(MindOptionOutcomeGate.recentReturns(jdbc,room.owner(),room.id(),
                setup.strategy(),setup.underlying(),setup.regime(),now)))held.add(setup);
        jdbc.sql("""
            INSERT INTO customer_notification(user_id,dedupe_key,engine,kind,title,message,occurred_at,room_id)
            VALUES(:owner,:key,:engine,'DAILY',:title,:message,:now,:room) ON CONFLICT(user_id,dedupe_key) DO NOTHING
            """).param("owner",room.owner()).param("key",key(room.id(),day)).param("engine",room.engine()).param("title",TITLE)
            .param("message",message(trades,skipped,held)).param("now",Timestamp.from(now)).param("room",room.id()).update();
    }

    static String message(List<Trade> trades,Map<String,Integer> skipped,List<Setup> held){
        var out=new ArrayList<String>();
        if(trades.isEmpty())out.add("No options trades closed today.");
        else{
            long pnl=trades.stream().mapToLong(Trade::pnl).sum(),cost=trades.stream().mapToLong(Trade::cost).sum();
            long won=trades.stream().filter(t->t.pnl()>0).count();
            out.add("Result: "+rupees(pnl)+" from "+trades.size()+(trades.size()==1?" trade, ":" trades, ")+won+" profitable.");
            out.add("Trading cost: "+rupees(cost)+" (charges and the buy-sell price gap). Before cost: "+rupees(pnl+cost)+".");
            var bySetup=new LinkedHashMap<Setup,long[]>();
            for(var t:trades){var v=bySetup.computeIfAbsent(t.setup(),k->new long[2]);v[0]+=t.pnl();v[1]++;}
            var order=Comparator.comparingLong((Map.Entry<Setup,long[]> e)->e.getValue()[0]);
            var best=bySetup.entrySet().stream().max(order).orElseThrow();
            var worst=bySetup.entrySet().stream().min(order).orElseThrow();
            if(best.getValue()[0]>0)out.add("Best: "+line(best));
            else out.add("No setup made money after cost.");
            if(worst.getValue()[0]<0)out.add("Worst: "+line(worst));
            var exits=new LinkedHashMap<String,Integer>();
            for(var t:trades)exits.merge(exit(t.exit()),1,Integer::sum);
            out.add("How trades ended: "+top(exits,4)+".");
        }
        if(!skipped.isEmpty()){
            var words=new LinkedHashMap<String,Integer>();
            skipped.forEach((reason,n)->words.merge(skip(reason),n,Integer::sum));
            out.add("Setups not taken: "+top(words,3)+".");
        }
        out.add(held.isEmpty()
            ?"Next session: nothing is held back. A setup needs "+MindOptionOutcomeGate.MIN_OUTCOMES+" results before Mind judges it."
            :"Next session: limited to one trial a day because they keep losing: "
                +String.join("; ",held.stream().map(Setup::words).toList())+".");
        return String.join("\n\n",out);
    }
    private static String line(Map.Entry<Setup,long[]> e){
        return e.getKey().words()+", "+rupees(e.getValue()[0])+" ("+e.getValue()[1]+(e.getValue()[1]==1?" trade).":" trades).");
    }
    private static String top(Map<String,Integer> counts,int limit){
        return String.join(", ",counts.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed())
            .limit(limit).map(e->e.getValue()+" "+e.getKey()).toList());
    }
    private static String market(String regime){
        return switch(regime==null?"":regime){
            case "TREND_UP"->"a rising market";case "TREND_DOWN"->"a falling market";
            case "RANGE"->"a sideways market";case "EXPANSION"->"a fast market";default->"an unlabelled market";
        };
    }
    private static String exit(String reason){
        return switch(reason==null?"":reason){
            case "OPTIONS_STOP_LOSS"->"stop-loss";case "OPTIONS_PROFIT_TARGET"->"profit target";
            case "OPTIONS_TRAILING_EXIT"->"profit protected";case "OPTIONS_INTRADAY_OR_EXPIRY_CUTOFF"->"end of day";
            default->"other";
        };
    }
    private static String skip(String reason){
        if(reason==null)return "other reasons";
        if(reason.startsWith("SIZING_"))return "over the loss limit";
        return switch(reason){
            case "MIND_STRATEGY_ALREADY_OPEN"->"already open";
            case MindOptionOutcomeGate.PAUSED->"held back after repeated losses";
            case MindOptionOutcomeGate.COOLING_OFF->"waiting after a stop-loss";
            case "OPTIONS_TRADING_COST_TOO_HIGH"->"too costly to trade";
            case "NO_EXECUTION_ATTEMPT_BEFORE_EXPIRY","MIND_OPPORTUNITY_EXPIRED"->"missed in time";
            default->"other checks not passed";
        };
    }
    private static String rupees(long paise){
        var format=NumberFormat.getIntegerInstance(Locale.of("en","IN"));
        long whole=Math.round(paise/100.0);
        return (whole<0?"-":"")+"₹"+format.format(Math.abs(whole));
    }
}
