package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import in.aitradingsystem.scanner.IntradayResearchIntegration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.mind.MindCatalogueRoutingPlan.Workload.*;
import static in.aitradingsystem.mind.MindCatalogueRoutingPlan.Evidence.*;

class MindCatalogueRoutingPlanTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final MindCatalogueRoutingPlan planner=new MindCatalogueRoutingPlan();

    @Test void coversAll232WithoutPretendingThatEveryEntryIsATickStrategy() throws Exception {
        var plan=planner.build(mapper);
        assertEquals(232,plan.items().size());
        assertEquals(232,plan.items().stream().map(MindCatalogueRoutingPlan.Item::strategyId).distinct().count());
        assertEquals(103,plan.items().stream().filter(i->i.evidence()==TYPED_RESEARCH_ROUTE).count());
        assertEquals(32,plan.items().stream().filter(i->i.evidence()==ADDITIONAL_DATA_REQUIRED).count());
        assertEquals(97,plan.items().stream().filter(i->i.evidence()==SEPARATE_RESEARCH_ROUTE).count());
        var counts=plan.counts();
        assertEquals(75L,counts.get(CANDLE_ENTRY).longValue());
        assertEquals(7L,counts.get(DAILY_CONTEXT_ENTRY).longValue());
        assertEquals(43L,counts.get(DERIVATIVES).longValue());
        assertEquals(17L,counts.get(FUNDAMENTAL).longValue());
        assertEquals(12L,counts.get(CORPORATE_EVENT).longValue());
        assertEquals(11L,counts.get(MARKET_REGIME).longValue());
        assertEquals(9L,counts.get(MICROSTRUCTURE).longValue());
        assertEquals(79,plan.forTrigger(MindCatalogueRoutingPlan.Trigger.CLOSED_CANDLE).size());
        assertEquals(2,plan.forTrigger(MindCatalogueRoutingPlan.Trigger.POSITION_OR_CLOCK_EVENT).size());
        assertEquals(5,plan.forTrigger(MindCatalogueRoutingPlan.Trigger.EXISTING_RISK_EVENT).size());
        assertTrue(plan.items().stream().allMatch(i->!i.declaredInputs().isEmpty()));
        assertTrue(plan.forTrigger(null).isEmpty());
    }

    @Test void missingDuplicateOrUnmappedCatalogueEntriesFailClosed() throws Exception {
        try(var in=getClass().getResourceAsStream("/intraday/intraday-strategy-classification.v1.json")){
            assertNotNull(in);
            var original=mapper.readTree(in);
            var routes=new IntradayResearchIntegration().catalogue();
            var missing=original.deepCopy();
            ((com.fasterxml.jackson.databind.node.ArrayNode)missing.path("entries")).remove(0);
            assertThrows(IllegalArgumentException.class,()->planner.build(missing,routes));
            var duplicate=original.deepCopy();
            var entries=(com.fasterxml.jackson.databind.node.ArrayNode)duplicate.path("entries");
            entries.add(entries.get(0).deepCopy());
            assertThrows(IllegalArgumentException.class,()->planner.build(duplicate,routes));
            var unknown=original.deepCopy();
            ((ObjectNode)unknown.path("entries").get(0)).put("intradayEligibilityProposal","UNKNOWN");
            assertThrows(IllegalArgumentException.class,()->planner.build(unknown,routes));
            assertThrows(IllegalArgumentException.class,()->planner.build(original,java.util.List.of()));
        }
    }
}
