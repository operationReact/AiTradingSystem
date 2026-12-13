package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Owner-facing evidence from the immutable research ledger, not an executable signal feed. */
@Service
public final class MindLiveDecisionEvidenceService {
    private final JdbcTemplate jdbc;
    private final GoldenSourceRightsRepository rights;
    private final MindExecutionRoutePlanner planner;
    private final Clock clock;

    public record Observation(UUID signalId,long instrumentId,String symbol,String strategyId,
            String direction,String provider,Instant candleAt,Instant evaluatedAt,Instant expiresAt,
            String evaluatorRevision) {}
    public record Decision(Observation observation,String freshness,String posture,
            boolean orderDispatchAuthorized) {}
    public record Snapshot(Instant asOf,List<Decision> decisions,boolean orderDispatchAuthorized) {
        public Snapshot { decisions=List.copyOf(decisions); }
    }

    public MindLiveDecisionEvidenceService(JdbcTemplate jdbc,GoldenSourceRightsRepository rights,
            MindExecutionRoutePlanner planner,Clock clock){
        this.jdbc=jdbc;this.rights=rights;this.planner=planner;this.clock=clock;
    }

    public Snapshot recent(int limit){
        if(limit<1||limit>100)throw new IllegalArgumentException("limit must be 1 to 100");
        Instant now=clock.instant();
        var observations=jdbc.query("""
            SELECT signal_id,instrument_id,trading_symbol,strategy_id,direction,data_provider,
                   candle_at,evaluated_at,expires_at,evaluator_revision
            FROM mind_live_research_signal
            WHERE decision_posture='RESEARCH_ONLY'
            ORDER BY candle_at DESC,signal_id
            LIMIT ?
            """,(rs,n)->new Observation(rs.getObject("signal_id",UUID.class),
                rs.getLong("instrument_id"),rs.getString("trading_symbol"),rs.getString("strategy_id"),
                rs.getString("direction"),rs.getString("data_provider"),rs.getTimestamp("candle_at").toInstant(),
                rs.getTimestamp("evaluated_at").toInstant(),rs.getTimestamp("expires_at").toInstant(),
                rs.getString("evaluator_revision")),limit);
        // Bound source entitlement lookups to the number of providers, not the roster size.
        Map<String,Boolean> allowed=new HashMap<>();
        var visible=observations.stream()
            .filter(o->allowed.computeIfAbsent(o.provider(),provider->displayAllowed(provider,now)))
            .map(o->decision(o,now)).toList();
        return new Snapshot(now,visible,false);
    }

    static Decision decision(Observation observation,Instant now){
        String freshness=observation.evaluatedAt().isAfter(now)?"FUTURE":
                now.isBefore(observation.expiresAt())?"UNEXPIRED":"EXPIRED";
        return new Decision(observation,freshness,"RESEARCH_ONLY",false);
    }

    boolean displayAllowed(String provider,Instant now){
        return rights.isPermitted(provider,"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            && rights.isPermitted(provider,"live_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,now)
            && rights.isPermitted(provider,"live_equity",GoldenSourceRightsRepository.Use.END_USER_DISPLAY,now);
    }

    /** Delegates all room, source, expiry and strategy certification checks to the existing planner. */
    public MindExecutionRoutePlanner.Plan qualify(UUID owner,UUID room,UUID signal){
        var plan=planner.plan(owner,room,signal);
        if(plan.dataProvider()!=null&&!displayAllowed(plan.dataProvider(),clock.instant())){
            return new MindExecutionRoutePlanner.Plan(room,signal,plan.selectedBroker(),plan.destination(),
                null,null,false,List.of("SIGNAL_DISPLAY_RIGHTS_UNAVAILABLE"),false,plan.asOf());
        }
        return plan;
    }
}
