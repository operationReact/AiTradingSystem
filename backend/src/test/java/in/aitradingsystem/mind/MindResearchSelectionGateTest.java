package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.mind.MindCatalogueRoutingPlan.*;
import static in.aitradingsystem.mind.MindResearchSelectionGate.*;
import static in.aitradingsystem.mind.MindResearchSelectionGate.Decision.*;

class MindResearchSelectionGateTest {
    private final MindResearchSelectionGate gate=new MindResearchSelectionGate();
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private static final String SCOPE="NSE:TEST";
    private static final String ID="strategy.STR-002";
    private static final String INPUT="OHLCV candles";
    private final Item entry=new Item(ID,"EMA","Trend Following",Workload.CANDLE_ENTRY,
            Trigger.CLOSED_CANDLE,Evidence.TYPED_RESEARCH_ROUTE,List.of(INPUT));
    private final InputStamp fresh=new InputStamp(SCOPE,NOW.minusSeconds(10),NOW.minusSeconds(5),NOW.plusSeconds(10));
    private final RegimeSnapshot up=new RegimeSnapshot(Regime.TRENDING_UP,fresh);

    private RegimeEvidence evidence(Regime regime,BigDecimal edge){
        return new RegimeEvidence(ID,SCOPE,regime,"held-out-test-fixture",NOW.minusSeconds(60),NOW.plusSeconds(60),edge);
    }
    private Context context(Trigger trigger,Set<String> adapters,Map<String,InputStamp> inputs,
                            RegimeSnapshot regime,Map<String,RegimeEvidence> evidence){
        return new Context(trigger,SCOPE,NOW,adapters,inputs,regime,evidence);
    }
    private Context valid(RegimeEvidence evidence){
        return context(Trigger.CLOSED_CANDLE,Set.of(ID),Map.of(INPUT,fresh),up,Map.of(ID,evidence));
    }

    @Test void positiveMatchingRegimeEvidencePermitsResearchOnly(){
        assertEquals(RESEARCH_ELIGIBLE,gate.evaluate(entry,valid(evidence(Regime.TRENDING_UP,BigDecimal.ONE))).decision());
        assertEquals(NONPOSITIVE_AFTER_COST_EDGE,gate.evaluate(entry,valid(evidence(Regime.TRENDING_UP,BigDecimal.ZERO))).decision());
        assertEquals(NONPOSITIVE_AFTER_COST_EDGE,gate.evaluate(entry,valid(evidence(Regime.TRENDING_UP,BigDecimal.ONE.negate()))).decision());
        assertEquals(REGIME_EVIDENCE_MISSING,gate.evaluate(entry,valid(evidence(Regime.RANGING,BigDecimal.ONE))).decision());
    }

    @Test void wrongTriggerAndAdapterNotReadyAvoidUnnecessaryWork(){
        assertEquals(WRONG_TRIGGER,gate.evaluate(entry,context(Trigger.FUNDAMENTAL_UPDATE,Set.of(ID),Map.of(),null,Map.of())).decision());
        assertEquals(ADAPTER_NOT_READY,gate.evaluate(entry,context(Trigger.CLOSED_CANDLE,Set.of(),Map.of(INPUT,fresh),up,Map.of())).decision());
    }

    @Test void absentFutureExpiredOrWrongScopeInputsAreRejected(){
        var stamps=List.of(new InputStamp(SCOPE,NOW,NOW.plusSeconds(1),NOW.plusSeconds(2)),
                new InputStamp(SCOPE,NOW.minusSeconds(10),NOW.minusSeconds(9),NOW),
                new InputStamp("OTHER",NOW.minusSeconds(10),NOW.minusSeconds(9),NOW.plusSeconds(1)),
                new InputStamp(SCOPE,NOW,NOW.minusSeconds(1),NOW.plusSeconds(1)));
        for(var stamp:stamps){
            var r=gate.evaluate(entry,context(Trigger.CLOSED_CANDLE,Set.of(ID),Map.of(INPUT,stamp),up,Map.of()));
            assertEquals(MISSING_OR_STALE_INPUT,r.decision());
            assertEquals(List.of(INPUT),r.missingInputs());
        }
        assertEquals(MISSING_OR_STALE_INPUT,gate.evaluate(entry,context(Trigger.CLOSED_CANDLE,Set.of(ID),Map.of(),up,Map.of())).decision());
    }

    @Test void unknownRegimeAndFutureOrExpiredResearchEvidenceDoNotQualify(){
        assertEquals(REGIME_UNAVAILABLE,gate.evaluate(entry,context(Trigger.CLOSED_CANDLE,Set.of(ID),
                Map.of(INPUT,fresh),new RegimeSnapshot(Regime.UNKNOWN,fresh),Map.of())).decision());
        assertEquals(REGIME_EVIDENCE_MISSING,gate.evaluate(entry,context(Trigger.CLOSED_CANDLE,Set.of(ID),
                Map.of(INPUT,fresh),up,Map.of())).decision());
        for(var proof:List.of(
                new RegimeEvidence(ID,SCOPE,Regime.TRENDING_UP,"test",NOW.plusSeconds(1),NOW.plusSeconds(2),BigDecimal.ONE),
                new RegimeEvidence(ID,SCOPE,Regime.TRENDING_UP,"test",NOW.minusSeconds(1),NOW,BigDecimal.ONE),
                new RegimeEvidence("strategy.STR-003",SCOPE,Regime.TRENDING_UP,"test",NOW.minusSeconds(1),NOW.plusSeconds(1),BigDecimal.ONE))){
            assertEquals(REGIME_EVIDENCE_MISSING,gate.evaluate(entry,valid(proof)).decision());
        }
    }

    @Test void controlsAreNeverSuppressedByAlphaGateAndContextResearchCanProduceEvidence(){
        var empty=context(Trigger.CLOSED_CANDLE,Set.of(),Map.of(),null,Map.of());
        for(var workload:List.of(Workload.POSITION_CONTROL,Workload.PORTFOLIO_CONTROL,Workload.EXECUTION_RESEARCH,Workload.EXISTING_RISK_GATE)){
            var control=new Item(ID,"control","control",workload,Trigger.EXISTING_RISK_EVENT,Evidence.TYPED_RESEARCH_ROUTE,List.of(INPUT));
            assertEquals(EXISTING_CONTROL_PATH,gate.evaluate(control,empty).decision());
        }
        var analytics=new Item(ID,"analytics","analytics",Workload.CANDLE_ANALYTICS,Trigger.CLOSED_CANDLE,Evidence.TYPED_RESEARCH_ROUTE,List.of(INPUT));
        assertEquals(RESEARCH_ELIGIBLE,gate.evaluate(analytics,context(Trigger.CLOSED_CANDLE,Set.of(ID),Map.of(INPUT,fresh),null,Map.of())).decision());
    }
}
