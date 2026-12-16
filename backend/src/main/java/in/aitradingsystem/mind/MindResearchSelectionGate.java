package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import in.aitradingsystem.mind.MindCatalogueRoutingPlan.Item;
import in.aitradingsystem.mind.MindCatalogueRoutingPlan.Trigger;
import in.aitradingsystem.mind.MindCatalogueRoutingPlan.Workload;

/**
 * Pure research admission decision. Input facts are supplied by a future
 * authorized evidence adapter; this class does not authenticate them or
 * approve trades. Existing risk/protection authority must run independently.
 */
public final class MindResearchSelectionGate {
    public enum Regime { TRENDING_UP, TRENDING_DOWN, RANGING, HIGH_VOLATILITY, UNKNOWN }
    public enum Decision {
        WRONG_TRIGGER, EXISTING_CONTROL_PATH, ADAPTER_NOT_READY, MISSING_OR_STALE_INPUT,
        REGIME_UNAVAILABLE, REGIME_EVIDENCE_MISSING, NONPOSITIVE_AFTER_COST_EDGE,
        RESEARCH_ELIGIBLE
    }
    public record InputStamp(String scope, Instant observedAt, Instant availableAt, Instant validUntil) {
        boolean validAt(String expectedScope,Instant cutoff){
            return expectedScope.equals(scope)&&observedAt!=null&&availableAt!=null&&validUntil!=null
                    &&!observedAt.isAfter(availableAt)&&!availableAt.isAfter(cutoff)
                    &&cutoff.isBefore(validUntil);
        }
    }
    public record RegimeSnapshot(Regime regime, InputStamp stamp) {}
    /** Net expectancy in basis points from held-out research, not a forecast or promised return. */
    public record RegimeEvidence(String strategyId, String scope, Regime regime, String evidenceRef,
                                 Instant availableAt, Instant expiresAt, BigDecimal netExpectancyBps) {
        boolean validAt(Item item,String expectedScope,Regime expected,Instant cutoff){
            return item.strategyId().equals(strategyId)&&expectedScope.equals(scope)&&expected==regime
                    &&evidenceRef!=null&&!evidenceRef.isBlank()&&availableAt!=null&&expiresAt!=null
                    &&!availableAt.isAfter(cutoff)&&cutoff.isBefore(expiresAt)&&netExpectancyBps!=null;
        }
    }
    public record Context(Trigger trigger,String scope,Instant cutoff,Set<String> readyResearchAdapters,
                          Map<String,InputStamp> inputs,RegimeSnapshot regime,
                          Map<String,RegimeEvidence> evidenceByStrategy) {
        public Context {
            if(trigger==null||scope==null||scope.isBlank()||cutoff==null)
                throw new IllegalArgumentException("event identity required");
            readyResearchAdapters=Set.copyOf(readyResearchAdapters);
            inputs=Map.copyOf(inputs);
            evidenceByStrategy=Map.copyOf(evidenceByStrategy);
        }
    }
    public record Reading(String strategyId,Decision decision,List<String> missingInputs) {
        public Reading {missingInputs=List.copyOf(missingInputs);}
    }

    public Reading evaluate(Item item,Context context){
        if(item==null||context==null)throw new IllegalArgumentException("item and event required");
        // Never let an alpha filter suppress the existing protective/risk/execution path.
        if(control(item.workload()))return reading(item,Decision.EXISTING_CONTROL_PATH);
        if(item.trigger()!=context.trigger())return reading(item,Decision.WRONG_TRIGGER);
        if(!context.readyResearchAdapters().contains(item.strategyId()))
            return reading(item,Decision.ADAPTER_NOT_READY);
        var missing=item.declaredInputs().stream().filter(input->{
            var stamp=context.inputs().get(input);
            return stamp==null||!stamp.validAt(context.scope(),context.cutoff());
        }).toList();
        if(!missing.isEmpty())return new Reading(item.strategyId(),Decision.MISSING_OR_STALE_INPUT,missing);
        // Only proposed entry/alpha research needs a regime-specific positive edge.
        // Context, analytics, model research and other non-entry studies may run
        // on their own valid events to generate evidence, without a circular dependency.
        if(entryResearch(item.workload())){
            var regime=context.regime();
            if(regime==null||regime.regime()==null||regime.regime()==Regime.UNKNOWN
                    ||regime.stamp()==null||!regime.stamp().validAt(context.scope(),context.cutoff()))
                return reading(item,Decision.REGIME_UNAVAILABLE);
            var evidence=context.evidenceByStrategy().get(item.strategyId());
            if(evidence==null||!evidence.validAt(item,context.scope(),regime.regime(),context.cutoff()))
                return reading(item,Decision.REGIME_EVIDENCE_MISSING);
            if(evidence.netExpectancyBps().signum()<=0)return reading(item,Decision.NONPOSITIVE_AFTER_COST_EDGE);
        }
        return reading(item,Decision.RESEARCH_ELIGIBLE);
    }

    private static boolean control(Workload workload){
        return switch(workload){
            case POSITION_CONTROL,PORTFOLIO_CONTROL,EXECUTION_RESEARCH,EXISTING_RISK_GATE -> true;
            default -> false;
        };
    }
    private static boolean entryResearch(Workload workload){
        return switch(workload){
            case CANDLE_ENTRY,DAILY_CONTEXT_ENTRY,UNIVERSE_ENTRY,DELIVERY_ENTRY,BORROW_ENTRY -> true;
            default -> false;
        };
    }
    private static Reading reading(Item item,Decision decision){
        return new Reading(item.strategyId(),decision,List.of());
    }
}
