package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionForwardLearningTest {
    @Test void frozenExitPolicyUsesStructureThresholds(){
        var range=MindOptionExitPolicy.choose("strategy.STR-196");
        assertEquals(range,MindOptionExitPolicy.restore(range.snapshot()));
        assertNull(MindOptionExitPolicy.priceReason(range,10000,999));
        assertEquals("OPTIONS_PROFIT_TARGET",MindOptionExitPolicy.priceReason(range,10000,1000));
        assertEquals("OPTIONS_STOP_LOSS",MindOptionExitPolicy.priceReason(range,10000,-700));
        assertTrue(range.trailing(10000,700,350));
        assertFalse(range.trailing(10000,699,300));
        assertFalse(range.trailing(10000,700,351));
        assertEquals(MindOptionExitPolicy.LEGACY,MindOptionExitPolicy.restore(null));
        assertThrows(IllegalStateException.class,()->MindOptionExitPolicy.restore("bad"));
        assertEquals(MindOptionExitPolicy.CROSS_EXPIRY,MindOptionExitPolicy.choose("strategy.STR-199"));
    }
    @Test void chronologicalHoldoutExcludesTrainingSessionAndNeverAutoPromotes(){
        var rows=new ArrayList<MindOptionForwardLearning.Outcome>();
        var day=Instant.parse("2026-12-18T04:00:00Z");
        for(int i=0;i<31;i++)rows.add(outcome(day.plusSeconds(i),100));
        for(int i=0;i<15;i++)rows.add(outcome(day.plusSeconds(86400*3+i),-100));
        var evidence=MindOptionForwardLearning.summarize(rows).getFirst();
        assertEquals(30,evidence.trainingCount());
        assertEquals(15,evidence.validationCount());
        assertEquals(1,evidence.excludedSameDay());
        assertEquals(0.01,evidence.trainingReturn(),1e-9);
        assertEquals(-0.01,evidence.validationReturn(),1e-9);
        assertEquals("REVIEW_ONLY",evidence.status());
        assertEquals("INSUFFICIENT_FORWARD_EVIDENCE",MindOptionForwardLearning.summarize(rows.subList(0,3)).getFirst().status());
    }
    @Test void researchExpiryContractMustBeExact(){
        var plan=MindOptionForwardPlan.parse("{\"legs\":[{\"expiry\":\"2026-12-24\"},{\"expiry\":\"2026-12-31\"},{\"expiry\":\"2026-12-24\"}]}");
        assertEquals(java.util.List.of(java.time.LocalDate.parse("2026-12-24"),java.time.LocalDate.parse("2026-12-31")),MindOptionForwardPlan.expiries(plan));
        assertTrue(MindOptionForwardPlan.expiries(MindOptionForwardPlan.parse("{\"legs\":[{\"expiry\":\"invalid\"}]}")).isEmpty());
    }
    private static MindOptionForwardLearning.Outcome outcome(Instant time,long pnl){
        return new MindOptionForwardLearning.Outcome("strategy.STR-196","RANGE",MindOptionExitPolicy.RANGE.snapshot(),pnl,10000,time);
    }
}
