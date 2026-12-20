package in.aitradingsystem.api;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

/** Bounded owner dashboard over persisted observations. No strategy or provider calls on refresh. */
@Service
public class MindOverviewReadService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final GoldenSourceRightsRepository rights;
    private in.aitradingsystem.marketdata.MarketSessionCalendar optionCalendar;
    @org.springframework.beans.factory.annotation.Value("${app.mind.advanced-option-analysis.enabled:true}")
    private boolean advancedOptionsEnabled=true;
    @org.springframework.beans.factory.annotation.Autowired
    void setOptionCalendar(in.aitradingsystem.marketdata.MarketSessionCalendar calendar){optionCalendar=calendar;}
    public MindOverviewReadService(JdbcTemplate jdbc, Clock clock, GoldenSourceRightsRepository rights) {
        this.jdbc=jdbc; this.clock=clock; this.rights=rights;
    }
    public record Engine(String engine,long candidates,long abstentions,long blocked,Instant latestAt,long recordedCandidates,String runtimeState) {
        public Engine(String engine,long candidates,long abstentions,long blocked,Instant latestAt,long recordedCandidates){
            this(engine,candidates,abstentions,blocked,latestAt,recordedCandidates,null);
        }
        public Engine(String engine,long candidates,long abstentions,long blocked,Instant latestAt){
            this(engine,candidates,abstentions,blocked,latestAt,candidates);
        }
    }
    public record Plan(long instrumentId,String exchange,BigDecimal entry,BigDecimal stop,BigDecimal target) {}
    public record Opportunity(String engine,String symbol,String strategy,String signal,String status,String reason,
            Instant evaluatedAt,Instant barAt,Instant expiresAt,String source,Plan plan,Assessment assessment,com.fasterxml.jackson.databind.JsonNode optionPlan) {}
    public record Assessment(String effect,String reason,Instant assessedAt,java.time.LocalDate providerAsOf) {}
    public record Analyst(String symbol,BigDecimal averageTarget,BigDecimal reportedUpsidePercent,
            Integer covering,Integer buy1y,Integer hold1y,Integer sell1y,Instant providerUpdatedAt,Instant acquiredAt) {}
    public record Preparation(String underlying,String regime,Instant barAt,Instant preparedAt,long hypotheses,String state) {}
    public record Overview(String contractVersion,boolean readOnly,Instant asOf,Instant windowStart,
            List<Engine> engines,List<Opportunity> opportunities,List<Analyst> analysts,String analystState,List<Preparation> optionPreparation) {
        public Overview(String contractVersion,boolean readOnly,Instant asOf,Instant windowStart,List<Engine> engines,List<Opportunity> opportunities,List<Analyst> analysts,String analystState){
            this(contractVersion,readOnly,asOf,windowStart,engines,opportunities,analysts,analystState,List.of());
        }
    }
    public record Recheck(String contractVersion,boolean readOnly,Instant asOf,String state,String explanation,
            Opportunity opportunity,BigDecimal referenceQuote,Instant quoteAt) {}
    private static final String COLUMNS="engine,symbol,strategy,signal,status,reason,evaluated_at,bar_at,expires_at,source";
    private static Instant time(java.sql.ResultSet r,int col) throws java.sql.SQLException {
        var t=r.getTimestamp(col);return t==null?null:t.toInstant();
    }
    private static Opportunity row(java.sql.ResultSet r,int n) throws java.sql.SQLException {
        return new Opportunity(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
            r.getString(6),time(r,7),time(r,8),time(r,9),r.getString(10),null,null,null);
    }
    private Opportunity withPlan(Opportunity o) {
        if(!"RESEARCH_CANDIDATE".equals(o.status())||o.strategy()==null)return o;
        if(o.engine().startsWith("OPTIONS_")){
            var payloads=jdbc.queryForList("""
                SELECT option_plan::text FROM mind_engine_observation
                WHERE engine=? AND symbol=? AND strategy=? AND evaluated_at=? AND option_plan IS NOT NULL LIMIT 2
                """,String.class,o.engine(),o.symbol(),o.strategy(),Timestamp.from(o.evaluatedAt()));
            if(payloads.size()==1){
                try {
                    var payload=new com.fasterxml.jackson.databind.ObjectMapper().readTree(payloads.getFirst());
                    return new Opportunity(o.engine(),o.symbol(),o.strategy(),o.signal(),o.status(),o.reason(),
                        o.evaluatedAt(),o.barAt(),o.expiresAt(),o.source(),null,o.assessment(),payload);
                }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){return o;}
            }
            return o;
        }
        List<Plan> plans=List.of();
        if("EQUITY_INTRADAY".equals(o.engine())) {
            plans=jdbc.query("""
                SELECT instrument_id,exchange,reference_price,invalidation_price,target_price
                FROM mind_live_research_signal WHERE trading_symbol=? AND strategy_id=? AND evaluated_at=?
                AND direction=? AND decision_posture='RESEARCH_ONLY' LIMIT 2
                """,MindOverviewReadService::plan,o.symbol(),o.strategy(),Timestamp.from(o.evaluatedAt()),o.signal());
        } else if(List.of("EQUITY_SWING","EQUITY_POSITIONAL").contains(o.engine())) {
            plans=jdbc.query("""
                SELECT c.instrument_id,c.exchange,c.entry_price,c.stop_price,c.target_price
                FROM research_scan_candidate c JOIN research_scan_outcome o ON o.scan_run_id=c.scan_run_id
                AND o.instrument_id=c.instrument_id AND o.strategy=c.strategy AND o.data_cutoff_at=c.signal_candle_time
                JOIN research_scan_run r ON r.id=o.scan_run_id
                JOIN instrument_master i ON i.instrument_id=c.instrument_id
                WHERE i.trading_symbol=? AND o.strategy=? AND o.recorded_at=? AND o.outcome='CANDIDATE'
                AND r.interval='ONE_DAY' AND r.status NOT IN ('RUNNING','FAILED') LIMIT 2
                """,MindOverviewReadService::plan,o.symbol(),o.strategy(),Timestamp.from(o.evaluatedAt()));
        }
        return new Opportunity(o.engine(),o.symbol(),o.strategy(),o.signal(),o.status(),o.reason(),o.evaluatedAt(),
            o.barAt(),o.expiresAt(),o.source(),plans.size()==1?plans.getFirst():null,o.assessment(),o.optionPlan());
    }
    private static Plan plan(java.sql.ResultSet r,int n)throws java.sql.SQLException{
        return new Plan(r.getLong(1),r.getString(2),r.getBigDecimal(3),r.getBigDecimal(4),r.getBigDecimal(5));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Overview read(){
        Instant now=clock.instant(),start=now.minusSeconds(7*86400L);
        var counts=jdbc.query("""
            SELECT engine,count(*) FILTER(WHERE status='RESEARCH_CANDIDATE' AND (expires_at IS NULL OR expires_at>?)),
                count(*) FILTER(WHERE status='NO_TRADE'),count(*) FILTER(WHERE status='BLOCKED'),max(evaluated_at),
                count(*) FILTER(WHERE status='RESEARCH_CANDIDATE')
            FROM (SELECT DISTINCT ON(engine,symbol,strategy) engine,status,expires_at,evaluated_at
                FROM mind_analysis_observations WHERE evaluated_at>=? AND evaluated_at<=?
                ORDER BY engine,symbol,strategy,evaluated_at DESC,
                    CASE status WHEN 'BLOCKED' THEN 0 WHEN 'NO_TRADE' THEN 1 ELSE 2 END) latest GROUP BY engine
            """,(r,n)->new Engine(r.getString(1),r.getLong(2),r.getLong(3),r.getLong(4),time(r,5),r.getLong(6)),
            Timestamp.from(now),Timestamp.from(start),Timestamp.from(now));
        var engines=CustomerMindAnalysisController.ENGINES.stream().map(e->counts.stream()
            .filter(r->e.equals(r.engine())).findFirst().orElse(new Engine(e,0,0,0,null)))
            .map(e->withRuntime(e,now)).toList();
        // Latest status wins: a newer NO_TRADE/BLOCKED must hide an older candidate.
        var observations=jdbc.query("""
            SELECT %s FROM (
              SELECT latest.*,row_number() OVER(PARTITION BY engine ORDER BY (expires_at IS NULL OR expires_at>?) DESC,evaluated_at DESC,symbol,strategy) AS engine_rank FROM (
                SELECT DISTINCT ON(engine,symbol,strategy) %s FROM mind_analysis_observations
                WHERE evaluated_at>=? AND evaluated_at<=?
                ORDER BY engine,symbol,strategy,evaluated_at DESC,
                    CASE status WHEN 'BLOCKED' THEN 0 WHEN 'NO_TRADE' THEN 1 ELSE 2 END
            ) latest WHERE status='RESEARCH_CANDIDATE'
            ) ranked ORDER BY engine_rank,CASE WHEN engine IN ('OPTIONS_INTRADAY','OPTIONS_POSITIONAL') THEN 0 ELSE 1 END,evaluated_at DESC,engine,symbol,strategy LIMIT 12
            """.formatted(COLUMNS,COLUMNS),MindOverviewReadService::row,Timestamp.from(now),
            Timestamp.from(start),Timestamp.from(now));
        List<Analyst> analysts=List.of();
        boolean permitted=rights.isPermitted("TRENDLYNE","stock_parameters",GoldenSourceRightsRepository.Use.END_USER_DISPLAY,now);
        if(permitted) analysts=jdbc.query("""
            SELECT stock_code,avg_target,avg_upside_percent,brokers_covering,buy_1y,hold_1y,sell_1y,
              provider_updated_at,acquired_at FROM trendlyne_stock_broker
            WHERE acquired_at<=? AND acquired_at>=? AND provider_updated_at<=? AND avg_target>0
            ORDER BY acquired_at DESC,stock_code LIMIT 12
            """,(r,n)->new Analyst(r.getString(1),r.getBigDecimal(2),r.getBigDecimal(3),
                (Integer)r.getObject(4),(Integer)r.getObject(5),(Integer)r.getObject(6),(Integer)r.getObject(7),
                time(r,8),time(r,9)),Timestamp.from(now),Timestamp.from(now.minusSeconds(7*86400L)),Timestamp.from(now));
        var preparation=jdbc.query("""
            SELECT underlying,regime,bar_at,prepared_at,hypotheses,state FROM mind_option_preparation
            WHERE prepared_at>=? AND prepared_at<=?
              AND underlying IN ('NSE_INDEX|Nifty 50','NSE_INDEX|Nifty Bank')
            ORDER BY prepared_at DESC,underlying LIMIT 8
            """,(r,n)->new Preparation(r.getString(1),r.getString(2),time(r,3),time(r,4),r.getLong(5),r.getString(6)),Timestamp.from(start),Timestamp.from(now));
        return new Overview("mind.overview.v1",true,now,start,engines,observations.stream().map(this::withPlan)
            .map(o->permitted?withAssessment(o,now):o).toList(),
            analysts,permitted?(analysts.isEmpty()?"NO_STORED_RECOMMENDATIONS":"AVAILABLE"):"DISPLAY_UNVERIFIED",preparation);
    }
    private Engine withRuntime(Engine e,Instant now){
        if(!e.engine().startsWith("OPTIONS_"))return e;
        String state=optionRuntimeState(advancedOptionsEnabled,optionCalendar==null?null:optionCalendar.isInsideFnoSession(now),e.latestAt(),now);
        return new Engine(e.engine(),e.candidates(),e.abstentions(),e.blocked(),e.latestAt(),e.recordedCandidates(),state);
    }
    static String optionRuntimeState(boolean enabled,Boolean open,Instant latest,Instant now){
        if(!enabled)return "DISABLED";
        if(open==null)return "SESSION_UNKNOWN";
        if(!open)return "MARKET_CLOSED";
        if(latest==null)return "AWAITING_FIRST_EVALUATION";
        if(latest.isBefore(now.minusSeconds(20*60)))return "OBSERVATION_DELAYED";
        return "RECENT_EVALUATION";
    }
    private Opportunity withAssessment(Opportunity o,Instant now){
        if(!o.engine().startsWith("EQUITY_")&&!"MULTIBAGGER".equals(o.engine()))return o;
        var evidence=jdbc.query("""
            SELECT effect,reason,assessed_at,provider_as_of FROM mind_trendlyne_assessment
            WHERE engine=? AND symbol=? AND strategy=? AND observation_at=? AND assessed_at<=?
            """,(r,n)->new Assessment(r.getString(1),r.getString(2),time(r,3),r.getObject(4,java.time.LocalDate.class)),
            o.engine(),o.symbol(),o.strategy()==null?"UNATTRIBUTED":o.strategy(),Timestamp.from(o.evaluatedAt()),Timestamp.from(now));
        return new Opportunity(o.engine(),o.symbol(),o.strategy(),o.signal(),o.status(),o.reason(),o.evaluatedAt(),o.barAt(),o.expiresAt(),o.source(),o.plan(),evidence.stream().findFirst().orElse(null),o.optionPlan());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public Recheck recheck(String engine,String symbol,String strategy,Instant evaluatedAt){
        Instant now=clock.instant();
        var rows=jdbc.query("SELECT "+COLUMNS+" FROM mind_analysis_observations WHERE engine=? AND symbol=? AND strategy=? "
            +"AND evaluated_at>=? AND evaluated_at<=? ORDER BY evaluated_at DESC,"
            +"CASE status WHEN 'BLOCKED' THEN 0 WHEN 'NO_TRADE' THEN 1 ELSE 2 END LIMIT 2",
            MindOverviewReadService::row,engine,symbol,strategy,Timestamp.from(now.minusSeconds(86400)),Timestamp.from(now));
        if(rows.isEmpty())return result(now,"UNAVAILABLE","No recent observation remains.",null,null,null);
        var o=withPlan(rows.getFirst());
        if(!Objects.equals(o.evaluatedAt(),evaluatedAt)||!"RESEARCH_CANDIDATE".equals(o.status())
            ||o.expiresAt()!=null&&!o.expiresAt().isAfter(now))
            return result(now,"INVALIDATED","The observation changed, expired or was rejected. Refresh the opportunity.",o,null,null);
        if(o.optionPlan()!=null)return result(now,"REVIEW_REQUIRED_RESEARCH_ONLY",
            "Recorded option structure is available. Fresh multi-leg quotes and an authorized basket ticket are required; no order can be prefilled.",o,null,null);
        if(o.plan()==null)return result(now,"NO_PLAN","No exact trade plan was recorded. Research only; no order can be prefilled.",o,null,null);
        var quotes=jdbc.query("SELECT ltp,exchange_at FROM market_last_tick WHERE instrument_id=?",
            (r,n)->new Object[]{r.getBigDecimal(1),time(r,2)},o.plan().instrumentId());
        if(quotes.isEmpty())return result(now,"WAIT","A current quote is unavailable.",o,null,null);
        var q=(BigDecimal)quotes.getFirst()[0];var at=(Instant)quotes.getFirst()[1];
        if(q==null||q.signum()<=0||at==null||at.isAfter(now)||at.isBefore(now.minusSeconds(30)))
            return result(now,"WAIT","Stored quote is stale or unavailable.",o,null,at);
        var p=o.plan();
        if(p.stop()==null||p.target()==null||p.entry()==null||p.stop().signum()<=0||p.target().signum()<=0||p.entry().signum()<=0||
           !("SHORT".equals(o.signal())?p.stop().compareTo(p.entry())>0&&p.target().compareTo(p.entry())<0:
                List.of("LONG","LONG_RESEARCH").contains(o.signal())&&p.stop().compareTo(p.entry())<0&&p.target().compareTo(p.entry())>0)||
           q.compareTo(p.stop().min(p.target()))<=0||q.compareTo(p.stop().max(p.target()))>=0)
            return result(now,"INVALIDATED","The recorded stop or target boundary has been reached, or levels are incomplete.",o,q,at);
        return result(now,"REVIEW_REQUIRED","Latest recorded observation and stored quote checked. This is not a fresh strategy evaluation or execution authorization.",o,q,at);
    }
    private static Recheck result(Instant now,String state,String reason,Opportunity o,BigDecimal q,Instant at){
        return new Recheck("mind.overview.recheck.v1",true,now,state,reason,o,q,at);
    }
}
