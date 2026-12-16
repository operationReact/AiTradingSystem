package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchService;
import in.aitradingsystem.mind.MindAdaptiveOutcomeService;
import java.util.UUID;
import in.aitradingsystem.provider.trendlyne.TrendlyneVerifiedEnrichmentWorker;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only aggregate evidence. No provider calls, raw research values,
 * historical replay promotion or execution authority. */
@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindResearchRuntimeEvidenceController {
    private final JdbcTemplate jdbc;
    private final CustomerIdentityStore identities;
    private final TrendlyneMindResearchService research;
    private final TrendlyneVerifiedEnrichmentWorker enrichment;
    private final Clock clock;
    private final MindAdaptiveOutcomeService adaptive;
    private final String ownerSubject;
    public CustomerMindResearchRuntimeEvidenceController(JdbcTemplate jdbc,CustomerIdentityStore identities,
            TrendlyneMindResearchService research,TrendlyneVerifiedEnrichmentWorker enrichment,Clock clock,MindAdaptiveOutcomeService adaptive,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject){
        this.jdbc=jdbc;this.identities=identities;this.research=research;
        this.enrichment=enrichment;this.clock=clock;this.ownerSubject=ownerSubject;this.adaptive=adaptive;
    }
    public record StrategyCoverage(String assetClass,long registered,long intradayScope,long dataReady,
            long evaluationCompleted,long currentCertified,long paperReadyFlags,long liveReadyFlags){}
    public record SignalCoverage(long observations,long distinctInstruments,long distinctStrategies,long unexpired){}
    public record DeliveryCoverage(long definitions,long mmDefinitions){}
    public record ForwardResult(String strategy,String direction,String provider,String evaluatorRevision,
            long entries,long closed,long wins,long open,java.math.BigDecimal netPnlPerShareSum){}
    public record Snapshot(String contractVersion,Instant asOf,Instant windowStart,
            List<StrategyCoverage> strategies,SignalCoverage signals,long activePaperContracts,
            DeliveryCoverage delivery,TrendlyneMindResearchService.ReuseMetrics reuse,
            TrendlyneVerifiedEnrichmentWorker.Status enrichment,boolean orderDispatchAuthorized,
            String experimentalPaperModel,List<ForwardResult> experimentalPaper){
        public Snapshot{strategies=List.copyOf(strategies);experimentalPaper=List.copyOf(experimentalPaper);}
    }
    @GetMapping("/research-runtime-evidence")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public ResponseEntity<Snapshot> evidence(Authentication auth){
        UUID owner=requireOwner(auth);
        Instant now=clock.instant(),start=now.minusSeconds(86400);
        Timestamp at=Timestamp.from(now);
        var strategies=jdbc.query("""
            SELECT asset_class,count(*),count(*) FILTER(WHERE intraday_in_scope),
                count(*) FILTER(WHERE intraday_in_scope AND data_readiness='READY'),
                count(*) FILTER(WHERE intraday_in_scope AND evaluation_status='COMPLETED'),
                count(*) FILTER(WHERE intraday_in_scope AND certification_status='CERTIFIED' AND certification_expires_at>?),
                count(*) FILTER(WHERE intraday_in_scope AND paper_ready AND certification_status='CERTIFIED' AND certification_expires_at>?),
                count(*) FILTER(WHERE intraday_in_scope AND live_ready AND certification_status='CERTIFIED' AND certification_expires_at>?)
            FROM intraday_strategy_eligibility GROUP BY asset_class ORDER BY asset_class
            """,(rs,n)->new StrategyCoverage(rs.getString(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),
                rs.getLong(5),rs.getLong(6),rs.getLong(7),rs.getLong(8)),at,at,at);
        var signals=jdbc.queryForObject("""
            SELECT count(*),count(DISTINCT instrument_id),count(DISTINCT strategy_id),
                count(*) FILTER(WHERE expires_at>?)
            FROM mind_live_research_signal WHERE candle_at>=? AND evaluated_at<=?
              AND decision_posture='RESEARCH_ONLY'
            """,(rs,n)->new SignalCoverage(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4)),
                at,Timestamp.from(start),at);
        Long contracts=jdbc.queryForObject("""
            SELECT count(*) FROM mind_live_paper_contract WHERE approved_at<=? AND expires_at>?
              AND revoked_at IS NULL
            """,Long.class,at,at);
        var delivery=jdbc.queryForObject("""
            SELECT count(*),count(*) FILTER(WHERE ticket_id LIKE 'MM-%') FROM trading_delivery_ticket
            """,(rs,n)->new DeliveryCoverage(rs.getLong(1),rs.getLong(2)));
        var forward=jdbc.query("""
            SELECT strategy_id,direction,provider,evaluator_revision,count(*),
                count(*) FILTER(WHERE exit_at IS NOT NULL),
                count(*) FILTER(WHERE net_pnl>0),
                count(*) FILTER(WHERE exit_at IS NULL),sum(net_pnl)
            FROM mind_equity_forward_paper
            WHERE owner_id=? AND entry_at>=? AND entry_at<=?
            GROUP BY strategy_id,direction,provider,evaluator_revision
            ORDER BY strategy_id,direction,provider,evaluator_revision LIMIT 501
            """,(rs,n)->new ForwardResult(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getLong(5),rs.getLong(6),rs.getLong(7),rs.getLong(8),rs.getBigDecimal(9)),
                owner,Timestamp.from(now.minusSeconds(30L*86400)),at);
        if(forward.size()>500)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Experimental PAPER report exceeds bounded groups");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Snapshot(
            "mind.research-runtime-evidence.v1",now,start,strategies,signals,contracts,delivery,
            research.reuseMetrics(),enrichment.status(),false,"FORWARD_ONE_SHARE_V1_30D_ESTIMATED_COSTS",forward));
    }
    @GetMapping("/adaptive-outcomes")
    public ResponseEntity<MindAdaptiveOutcomeService.Report> adaptive(Authentication auth){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(adaptive.inspect(requireOwner(auth)));
    }
    private UUID requireOwner(Authentication auth){
        if(ownerSubject.isBlank()||!(auth instanceof JwtAuthenticationToken jwt)
                ||!ownerSubject.equals(jwt.getToken().getSubject())||jwt.getToken().getIssuer()==null
                ||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
    }
}
