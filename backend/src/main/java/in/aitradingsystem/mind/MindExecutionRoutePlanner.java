package in.aitradingsystem.mind;

import in.aitradingsystem.execution.TradingExecutionAuthority;
import in.aitradingsystem.marketdata.BrokerCapabilityRegistry;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.certification.IntradayStrategyEligibilityService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Broker-independent account route planning. Data-source provenance is not an
 * execution destination. No order, funds movement, live credential or broker
 * transport is invoked by this class. A plan is NOT execution authorization.
 */
@Service
public final class MindExecutionRoutePlanner {
    private final MindBrokerPreferenceService preferences;
    private final TradingExecutionAuthority authority;
    private final BrokerCapabilityRegistry registry;
    private final GoldenSourceRightsRepository rights;
    private final IntradayStrategyEligibilityService eligibility;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public record Configuration(String platformDefault, String selectedBroker,
            List<String> enabledBrokers, String tradingMode, String executionMode,
            String destination, int fundedIntradayPaperRooms, boolean automaticBrokerFallback,
            boolean orderDispatchAuthorized, Instant asOf) {
        public Configuration { enabledBrokers=List.copyOf(enabledBrokers); }
    }
    public record Signal(UUID id, String strategyId, String dataProvider,
            String direction, Instant evaluatedAt, Instant expiresAt,String evaluatorRevision) {}
    public record Plan(UUID roomId, UUID signalId, String selectedBroker,
            String destination, String dataProvider, String strategyId,
            boolean paperCertificationPresent, List<String> blockers,
            boolean orderDispatchAuthorized, Instant asOf) {
        public Plan { blockers=List.copyOf(blockers); }
    }

    public MindExecutionRoutePlanner(MindBrokerPreferenceService preferences,
            TradingExecutionAuthority authority,BrokerCapabilityRegistry registry,
            GoldenSourceRightsRepository rights,IntradayStrategyEligibilityService eligibility,
            JdbcTemplate jdbc,Clock clock){
        this.preferences=preferences;this.authority=authority;this.registry=registry;
        this.rights=rights;this.eligibility=eligibility;this.jdbc=jdbc;this.clock=clock;
    }

    public Configuration configuration(UUID owner){
        if(owner==null)throw new IllegalArgumentException("Owner required");
        var p=preferences.get(owner);
        var a=authority.current();
        Integer count=jdbc.queryForObject("""
            SELECT count(*)::integer FROM customer_trading_room r
            JOIN customer_paper_account w ON w.room_id=r.id AND w.user_id=r.user_id
            WHERE r.user_id=? AND r.mode='PAPER' AND r.focus='INTRADAY'
              AND r.market_scope='EQUITY' AND r.status='PAPER_FUNDED'
              AND w.halted=FALSE AND w.available_cash_paise>0
            """,Integer.class,owner);
        return configuration(p,a,registry.route(BrokerCapabilityRegistry.Capability.ORDER_EXECUTION).primary(),
                count==null?0:count,clock.instant());
    }

    static Configuration configuration(MindBrokerPreferenceService.Preference p,
            TradingExecutionAuthority.Snapshot a,BrokerCapabilityRegistry.Broker primary,
            int rooms,Instant now){
        var enabled=new ArrayList<String>();
        if(p!=null&&p.valid()){
            if(p.flattradeEnabled())enabled.add("FLATTRADE");
            if(p.upstoxEnabled())enabled.add("UPSTOX");
            if(p.angelOneEnabled())enabled.add("ANGEL_ONE");
        }
        String selected=p!=null&&p.valid()?p.defaultBroker():"NONE";
        String destination="NONE".equals(selected)?"DISABLED":
                "PAPER".equals(a.tradingMode())?"PAPER_SIMULATOR":"LIVE_UNAVAILABLE";
        return new Configuration(primary.name(),selected,enabled,a.tradingMode(),
                a.orderExecutionMode().name(),destination,rooms,false,false,now);
    }

    /** Internal preflight for a specific persisted research signal and an explicitly chosen room.
     * The result never grants permission to execute an unverified evaluator revision. */
    public Plan plan(UUID owner,UUID roomId,UUID signalId){
        if(owner==null||roomId==null||signalId==null)throw new IllegalArgumentException("Explicit owner, room and signal required");
        var config=configuration(owner);
        Instant now=clock.instant();
        var blockers=new ArrayList<String>();
        if("NONE".equals(config.selectedBroker()))blockers.add("EXECUTION_ACCOUNT_DISABLED");
        if(!"PAPER".equals(config.tradingMode()))blockers.add("LIVE_DISPATCH_NOT_AVAILABLE");
        if(!"AUTOMATED".equals(config.executionMode()))blockers.add("AUTOMATED_PAPER_MODE_REQUIRED");
        Boolean room=jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM customer_trading_room r
            JOIN customer_paper_account w ON w.room_id=r.id AND w.user_id=r.user_id
            WHERE r.id=? AND r.user_id=? AND r.mode='PAPER' AND r.focus='INTRADAY'
              AND r.market_scope='EQUITY' AND r.status='PAPER_FUNDED'
              AND w.halted=FALSE AND w.available_cash_paise>0)
            """,Boolean.class,roomId,owner);
        if(!Boolean.TRUE.equals(room)){
            // Do not disclose signal metadata when the caller lacks a usable owned room.
            blockers.add("OWNED_FUNDED_INTRADAY_ROOM_REQUIRED");
            return new Plan(roomId,signalId,config.selectedBroker(),config.destination(),
                    null,null,false,blockers,false,now);
        }
        var found=jdbc.query("""
            SELECT signal_id,strategy_id,data_provider,direction,evaluated_at,expires_at,evaluator_revision
            FROM mind_live_research_signal WHERE signal_id=? AND decision_posture='RESEARCH_ONLY'
            """,(rs,n)->new Signal(rs.getObject("signal_id",UUID.class),rs.getString("strategy_id"),
                rs.getString("data_provider"),rs.getString("direction"),rs.getTimestamp("evaluated_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),rs.getString("evaluator_revision")),signalId);
        if(found.size()!=1){
            blockers.add("SIGNAL_UNAVAILABLE");
            return new Plan(roomId,signalId,config.selectedBroker(),config.destination(),
                    null,null,false,blockers,false,now);
        }
        var signal=found.getFirst();
        if(!rights.isPermitted(signal.dataProvider(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
                ||!rights.isPermitted(signal.dataProvider(),"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now)){
            blockers.add("SIGNAL_SOURCE_USE_UNAVAILABLE");
            return new Plan(roomId,signalId,config.selectedBroker(),config.destination(),
                    null,null,false,blockers,false,now);
        }
        if(signal.evaluatedAt().isAfter(now)||!now.isBefore(signal.expiresAt()))blockers.add("SIGNAL_EXPIRED_OR_FUTURE");
        if(!"LONG".equals(signal.direction()))blockers.add("SHORT_ENTRY_SIMULATOR_NOT_AVAILABLE");
        boolean certified=signal.strategyId().matches("STR-[0-9]{3}")
                &&eligibility.executableForPaper("strategy."+signal.strategyId());
        if(!certified)blockers.add("STRATEGY_PAPER_CERTIFICATION_UNAVAILABLE");
        // Registry certification is necessary but not sufficient. An independent
        // exact-revision receipt is required; this read-only plan never grants dispatch.
        boolean exact=certified&&Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM mind_live_paper_contract
              WHERE strategy_id=? AND evaluator_revision=? AND provider=?
                AND execution_contract=? AND approved_at<=? AND expires_at>? AND revoked_at IS NULL)
            """,Boolean.class,"strategy."+signal.strategyId(),signal.evaluatorRevision(),
            signal.dataProvider(),MindLivePaperBridge.CONTRACT,java.sql.Timestamp.from(now),java.sql.Timestamp.from(now)));
        if(!exact)blockers.add("SIGNAL_TO_ORDER_CONTRACT_NOT_CERTIFIED");
        return new Plan(roomId,signalId,config.selectedBroker(),config.destination(),
                signal.dataProvider(),signal.strategyId(),certified,blockers,false,now);
    }
}
