package in.aitradingsystem.api;

import in.aitradingsystem.user.CustomerIdentityStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Independent owner research read model. The source tables contain observations, not orders. */
@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindAnalysisController {
    private final JdbcTemplate jdbc;
    private final CustomerIdentityStore identities;
    private final Clock clock;
    private final String ownerSubject;
    @org.springframework.beans.factory.annotation.Autowired
    private in.aitradingsystem.provider.trendlyne.MindTrendlyneIntelligence trendlyne;
    public CustomerMindAnalysisController(JdbcTemplate jdbc,CustomerIdentityStore identities,Clock clock,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject) {
        this.jdbc=jdbc;this.identities=identities;this.clock=clock;this.ownerSubject=ownerSubject;
    }
    public record Decision(String engine,Instant evaluatedAt,String symbol,String strategy,String status,
            String signal,String reason,String source,Instant barAt,Instant expiresAt,String revision){}
    public record Strategy(String engine,String strategy,long observations,long abstentions,long blocked){}
    public record Period(int days,long equityObservations,long optionCandidates,long optionAbstentions,long optionBlocked){}
    public record EnginePeriod(String engine,int days,long candidates,long abstentions,long blocked){}
    public record Analysis(String contractVersion,Instant asOf,boolean readOnly,List<Decision> decisions,
            List<Decision> latestOptions,List<Strategy> strategies,List<Period> periods,
            List<Decision> latestEngines,List<EnginePeriod> enginePeriods){}
    static final List<String> ENGINES=List.of("EQUITY_INTRADAY","EQUITY_SWING","EQUITY_POSITIONAL",
        "OPTIONS_INTRADAY","OPTIONS_POSITIONAL","FUTURES_INTRADAY","FUTURES_POSITIONAL","MULTIBAGGER");
    @org.springframework.beans.factory.annotation.Autowired
    private MindOverviewReadService overview;
    @GetMapping("/analysis/overview")
    public ResponseEntity<MindOverviewReadService.Overview> overview(Authentication auth) {
        requireOwner(auth);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(overview.read());
    }
    @org.springframework.beans.factory.annotation.Autowired
    private MindIdeasReadService ideas;
    /** One ranked idea per stock and engine; engine=ALL gives the best current ideas across engines. */
    @GetMapping("/analysis/ideas")
    public ResponseEntity<MindIdeasReadService.Ideas> ideas(Authentication auth,
            @RequestParam(defaultValue="ALL") String engine,@RequestParam(defaultValue="30") int limit) {
        requireOwner(auth);
        if(!"ALL".equals(engine)&&!ENGINES.contains(engine))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown engine");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ideas.read(engine,limit));
    }
    @GetMapping("/analysis/overview/recheck")
    public ResponseEntity<MindOverviewReadService.Recheck> recheck(Authentication auth,
            @RequestParam String engine,@RequestParam String symbol,@RequestParam String strategy,
            @RequestParam Instant evaluatedAt) {
        requireOwner(auth);
        if(!ENGINES.contains(engine)||symbol.isBlank()||symbol.length()>120||strategy.isBlank()||strategy.length()>80)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid observation key");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(overview.recheck(engine,symbol,strategy,evaluatedAt));
    }
    @GetMapping("/analysis")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=20)
    public ResponseEntity<Analysis> analysis(Authentication auth) {
        requireOwner(auth);
        Instant now=clock.instant();
        Timestamp end=Timestamp.from(now),start=Timestamp.from(now.minusSeconds(30L*86400));
        var merged=new java.util.ArrayList<Decision>();
        var latestEngines=new java.util.ArrayList<Decision>();
        for(String engine:ENGINES){
            var recent=jdbc.query("""
                SELECT engine,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,expires_at,revision
                FROM mind_analysis_observations WHERE engine=? AND evaluated_at>=? AND evaluated_at<=?
                ORDER BY evaluated_at DESC,symbol,strategy LIMIT 40
                """,CustomerMindAnalysisController::decision,engine,start,end);
            if(!recent.isEmpty())latestEngines.add(recent.getFirst());
            merged.addAll(recent);
        }
        var latest=jdbc.query("""
            SELECT DISTINCT ON (horizon) 'OPTIONS_'||horizon,evaluated_at,underlying,strategy_id,status,signal,
                reason_code,candle_source,bar_at,NULL::timestamptz,NULL::varchar
            FROM mind_option_analysis_receipt WHERE evaluated_at<=?
            ORDER BY horizon,evaluated_at DESC
            """,CustomerMindAnalysisController::decision,end);
        var strategies=jdbc.query("""
            SELECT engine,COALESCE(strategy,'UNATTRIBUTED'),
                count(*) FILTER(WHERE status='RESEARCH_CANDIDATE'),
                count(*) FILTER(WHERE status='NO_TRADE'),count(*) FILTER(WHERE status='BLOCKED')
            FROM mind_analysis_observations WHERE evaluated_at>=? AND evaluated_at<=?
            GROUP BY engine,strategy ORDER BY 1,2 LIMIT 1001
            """,(rs,num)->new Strategy(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getLong(4),rs.getLong(5)),start,end);
        if(strategies.size()>1000)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Analysis strategy coverage exceeds bound");
        var enginePeriods=jdbc.query("""
            WITH windows(days) AS (VALUES (1),(7),(30))
            SELECT engine,days,
                count(*) FILTER(WHERE status='RESEARCH_CANDIDATE'),
                count(*) FILTER(WHERE status='NO_TRADE'),
                count(*) FILTER(WHERE status='BLOCKED')
            FROM mind_analysis_observations CROSS JOIN windows
            WHERE evaluated_at>=? AND evaluated_at<=?
              AND evaluated_at>=CAST(? AS timestamptz)-days*INTERVAL '1 day'
            GROUP BY engine,days ORDER BY engine,days
            """,(rs,num)->new EnginePeriod(rs.getString(1),rs.getInt(2),rs.getLong(3),rs.getLong(4),rs.getLong(5)),start,end,end);
        var periods=new java.util.ArrayList<Period>();
        for(int days:new int[]{1,7,30}){
            long eq=0,oc=0,on=0,ob=0;
            for(var r:enginePeriods)if(r.days()==days){
                if(r.engine().startsWith("EQUITY_"))eq+=r.candidates();
                if(r.engine().startsWith("OPTIONS_")){oc+=r.candidates();on+=r.abstentions();ob+=r.blocked();}
            }
            periods.add(new Period(days,eq,oc,on,ob));
        }
        merged.sort(java.util.Comparator.comparing(Decision::evaluatedAt).reversed());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Analysis(
            "mind.analysis.v1",now,true,List.copyOf(merged),List.copyOf(latest),List.copyOf(strategies),List.copyOf(periods),
            List.copyOf(latestEngines),List.copyOf(enginePeriods)));
    }
    @GetMapping("/analysis/intelligence")
    @Transactional(readOnly=true,timeout=15)
    public ResponseEntity<in.aitradingsystem.provider.trendlyne.MindTrendlyneIntelligence.Summary> intelligence(Authentication auth) {
        requireOwner(auth);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trendlyne.summary());
    }
    public record DecisionPage(String contractVersion,boolean readOnly,Instant asOf,List<Decision> decisions){}
    @GetMapping("/analysis/decisions")
    @Transactional(readOnly=true,timeout=15)
    public ResponseEntity<DecisionPage> decisions(Authentication auth,
            @RequestParam(required=false) String engine,@RequestParam(required=false) String strategy,
            @RequestParam(required=false) String status) {
        requireOwner(auth);
        if(engine!=null&&!ENGINES.contains(engine)||strategy!=null&&(engine==null||strategy.length()>80||strategy.isBlank())
            ||status!=null&&!java.util.Set.of("RESEARCH_CANDIDATE","NO_TRADE","BLOCKED").contains(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid analysis filter");
        Instant now=clock.instant();
        String sql="""
            SELECT engine,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,expires_at,revision
            FROM mind_analysis_observations WHERE evaluated_at>=? AND evaluated_at<=?
            """;
        var args=new java.util.ArrayList<Object>();
        args.add(Timestamp.from(now.minusSeconds(30L*86400)));args.add(Timestamp.from(now));
        if(engine!=null){sql+=" AND engine=?";args.add(engine);}
        if(strategy!=null){sql+=" AND strategy=?";args.add(strategy);}
        if(status!=null){sql+=" AND status=?";args.add(status);}
        sql+=" ORDER BY evaluated_at DESC,symbol,strategy LIMIT 100";
        var rows=jdbc.query(sql,CustomerMindAnalysisController::decision,args.toArray());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new DecisionPage("mind.analysis.decisions.v1",true,now,List.copyOf(rows)));
    }
    private static Decision decision(java.sql.ResultSet rs,int num) throws java.sql.SQLException {
        return new Decision(rs.getString(1),rs.getTimestamp(2).toInstant(),rs.getString(3),rs.getString(4),
            rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
            rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),
            rs.getTimestamp(10)==null?null:rs.getTimestamp(10).toInstant(),rs.getString(11));
    }
    private void requireOwner(Authentication auth) {
        if(ownerSubject.isBlank()||!(auth instanceof JwtAuthenticationToken jwt)
                ||!ownerSubject.equals(jwt.getToken().getSubject())||jwt.getToken().getIssuer()==null
                ||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
    }
}
