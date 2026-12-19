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
    public CustomerMindAnalysisController(JdbcTemplate jdbc,CustomerIdentityStore identities,Clock clock,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject) {
        this.jdbc=jdbc;this.identities=identities;this.clock=clock;this.ownerSubject=ownerSubject;
    }
    public record Decision(String engine,Instant evaluatedAt,String symbol,String strategy,String status,
            String signal,String reason,String source,Instant barAt,Instant expiresAt,String revision){}
    public record Strategy(String engine,String strategy,long observations,long abstentions,long blocked){}
    public record Period(int days,long equityObservations,long optionCandidates,long optionAbstentions,long optionBlocked){}
    public record Analysis(String contractVersion,Instant asOf,boolean readOnly,List<Decision> decisions,
            List<Decision> latestOptions,List<Strategy> strategies,List<Period> periods){}
    @GetMapping("/analysis")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public ResponseEntity<Analysis> analysis(Authentication auth) {
        requireOwner(auth);
        Instant now=clock.instant();
        Timestamp end=Timestamp.from(now),start=Timestamp.from(now.minusSeconds(30L*86400));
        var equity=jdbc.query("""
            SELECT evaluated_at,trading_symbol,strategy_id,direction,data_provider,candle_at,expires_at,evaluator_revision
            FROM mind_live_research_signal WHERE candle_at>=? AND evaluated_at<=?
              AND decision_posture='RESEARCH_ONLY'
            ORDER BY evaluated_at DESC,signal_id LIMIT 100
            """,(rs,n)->new Decision("EQUITY_INTRADAY",rs.getTimestamp(1).toInstant(),rs.getString(2),rs.getString(3),
                "RESEARCH_CANDIDATE",rs.getString(4),"STRATEGY_OBSERVATION_RECORDED",rs.getString(5),
                rs.getTimestamp(6).toInstant(),rs.getTimestamp(7).toInstant(),rs.getString(8)),start,end);
        var options=jdbc.query("""
            SELECT horizon,evaluated_at,underlying,strategy_id,status,signal,reason_code,candle_source,bar_at
            FROM mind_option_analysis_receipt WHERE evaluated_at>=? AND evaluated_at<=?
            ORDER BY evaluated_at DESC,horizon LIMIT 100
            """,CustomerMindAnalysisController::optionDecision,start,end);
        var latest=jdbc.query("""
            SELECT DISTINCT ON (horizon)
                horizon,evaluated_at,underlying,strategy_id,status,signal,reason_code,candle_source,bar_at
            FROM mind_option_analysis_receipt WHERE evaluated_at<=?
            ORDER BY horizon,evaluated_at DESC
            """,CustomerMindAnalysisController::optionDecision,end);
        var strategies=jdbc.query("""
            SELECT 'EQUITY_INTRADAY',strategy_id,count(*),0,0
            FROM mind_live_research_signal WHERE candle_at>=? AND evaluated_at<=?
              AND decision_posture='RESEARCH_ONLY' GROUP BY strategy_id
            UNION ALL
            SELECT 'OPTIONS_'||horizon,COALESCE(strategy_id,'UNATTRIBUTED'),
                count(*) FILTER(WHERE status='RESEARCH_CANDIDATE'),
                count(*) FILTER(WHERE status='NO_TRADE'),count(*) FILTER(WHERE status='BLOCKED')
            FROM mind_option_analysis_receipt WHERE evaluated_at>=? AND evaluated_at<=?
            GROUP BY horizon,strategy_id
            ORDER BY 1,2 LIMIT 501
            """,(rs,n)->new Strategy(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getLong(4),rs.getLong(5)),start,end,start,end);
        if(strategies.size()>500)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Analysis strategy coverage exceeds bound");
        var periods=jdbc.query("""
            WITH windows(days) AS (VALUES (1),(7),(30))
            SELECT days,
                (SELECT count(*) FROM mind_live_research_signal
                    WHERE candle_at>=CAST(? AS timestamptz)-days*INTERVAL '1 day'
                    AND evaluated_at<=? AND decision_posture='RESEARCH_ONLY'),
                (SELECT count(*) FROM mind_option_analysis_receipt
                    WHERE evaluated_at>=CAST(? AS timestamptz)-days*INTERVAL '1 day'
                    AND evaluated_at<=? AND status='RESEARCH_CANDIDATE'),
                (SELECT count(*) FROM mind_option_analysis_receipt
                    WHERE evaluated_at>=CAST(? AS timestamptz)-days*INTERVAL '1 day'
                    AND evaluated_at<=? AND status='NO_TRADE'),
                (SELECT count(*) FROM mind_option_analysis_receipt
                    WHERE evaluated_at>=CAST(? AS timestamptz)-days*INTERVAL '1 day'
                    AND evaluated_at<=? AND status='BLOCKED')
            FROM windows ORDER BY days
            """,(rs,n)->new Period(rs.getInt(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getLong(5)),
                end,end,end,end,end,end,end,end);
        var merged=new java.util.ArrayList<>(equity);
        merged.addAll(options);
        merged.sort(java.util.Comparator.comparing(Decision::evaluatedAt).reversed());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Analysis(
            "mind.analysis.v1",now,true,List.copyOf(merged),List.copyOf(latest),List.copyOf(strategies),List.copyOf(periods)));
    }
    private static Decision optionDecision(java.sql.ResultSet rs,int n) throws java.sql.SQLException {
        return new Decision("OPTIONS_"+rs.getString(1),rs.getTimestamp(2).toInstant(),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
                rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),null,null);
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
