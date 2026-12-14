package in.aitradingsystem.scanner;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindEnrichmentPriorityTest {
    private static final Instant BAR=Instant.parse("2026-12-14T04:00:00Z");
    private static MindLiveRuntime.RuleReceipt rule(String id,String direction,String outcome){
        return new MindLiveRuntime.RuleReceipt(id,direction,outcome);
    }
    private static MindLiveRuntime.RuleBatch batch(Instant bar,MindLiveRuntime.RuleReceipt... rules){
        return new MindLiveRuntime.RuleBatch(bar,List.of(rules));
    }
    @Test void selectsFreshDistinctObservationsAndReportsDeferredWithoutRescanning(){
        var roster=Map.of(1L,"AAA",2L,"BBB",3L,"CCC",4L,"DDD",5L,"EEE");
        var longSignal=rule("STR001","LONG","OBSERVATION");
        var evidence=Map.of(
            1L,batch(BAR,longSignal,longSignal,rule("STR002","LONG","NO_SIGNAL")),
            2L,batch(BAR,longSignal,rule("STR002","SHORT","OBSERVATION")),
            3L,batch(BAR.minusSeconds(300),longSignal),
            4L,batch(BAR,rule("STR003","LONG","WARMING_UP")),
            99L,batch(BAR,longSignal));
        var result=MindEnrichmentPriority.select(BAR.plusSeconds(300),BAR,roster,evidence,1);
        assertEquals(5,result.rosterSize());
        assertEquals(3,result.freshStocks());
        assertEquals(2,result.staleOrMissingStocks());
        assertEquals(2,result.eligibleStocks());
        assertEquals(1,result.deferredStocks());
        assertEquals(List.of(new MindEnrichmentPriority.Candidate(2L,"BBB",2)),result.candidates());
    }
    @Test void closedMarketOrNoFreshBarReturnsNoCandidates(){
        var result=MindEnrichmentPriority.select(BAR,null,Map.of(1L,"AAA"),
            Map.of(1L,batch(BAR,rule("STR001","LONG","OBSERVATION"))),200);
        assertEquals(0,result.eligibleStocks());
        assertEquals(1,result.staleOrMissingStocks());
        assertTrue(result.candidates().isEmpty());
    }
    @Test void tiesDeterministicAndLimitBounded(){
        var receipt=batch(BAR,rule("STR001","LONG","OBSERVATION"));
        var result=MindEnrichmentPriority.select(BAR,BAR,Map.of(2L,"ZZZ",1L,"AAA"),
                Map.of(2L,receipt,1L,receipt),2);
        assertEquals(List.of(1L,2L),result.candidates().stream()
                .map(MindEnrichmentPriority.Candidate::instrumentId).toList());
        assertThrows(IllegalArgumentException.class,()->MindEnrichmentPriority.select(
                BAR,BAR,Map.of(),Map.of(),1501));
    }
}
