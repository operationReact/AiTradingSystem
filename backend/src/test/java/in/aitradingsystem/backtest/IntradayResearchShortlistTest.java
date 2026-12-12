package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.*;
import in.aitradingsystem.backtest.IntradayResearchShortlist.HoldoutStatus;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayResearchShortlistTest {
    private static Metrics metric(int n,int net,int dd){
        return new Metrics(n,0,0,n,BigDecimal.ZERO,BigDecimal.valueOf(net),BigDecimal.ZERO,
                BigDecimal.valueOf(net),BigDecimal.valueOf(dd),Optional.empty());
    }
    private static Evaluation e(String id,int trades,int net,int dd,int holdTrades,int holdNet){
        return new Evaluation(id,Direction.LONG,metric(trades,net,dd),metric(holdTrades,holdNet,0),trades,holdTrades);
    }
    private static Batch batch(Status status,Evaluation... es){
        return new Batch(status,"FIXTURE-EQ",LocalDate.of(2025,1,1),LocalDate.of(2025,6,1),
                100,80,20,List.of(es),"synthetic");
    }
    @Test void holdoutNeverChangesRankingOrBackfillsRejectedCandidates(){
        var result=IntradayResearchShortlist.select(batch(Status.COMPLETE_UNCERTIFIED,
                e("A",40,20,5,20,-100),e("B",40,10,1,2,500),e("C",50,5,1,50,900)),2,30,10);
        assertEquals(List.of("A","B"),result.stream().map(x->x.evaluation().strategyId()).toList());
        assertEquals(HoldoutStatus.NON_POSITIVE_NET,result.get(0).holdoutStatus());
        assertEquals(HoldoutStatus.INSUFFICIENT_TRADES,result.get(1).holdoutStatus());
    }
    @Test void inadequateDevelopmentSamplesAndNonPositiveNetAreExcluded(){
        var result=IntradayResearchShortlist.select(batch(Status.COMPLETE_UNCERTIFIED,
                e("A",29,100,0,50,100),e("B",40,0,0,50,100),e("C",30,1,1,10,1)),10,30,10);
        assertEquals(1,result.size());
        assertEquals("C",result.get(0).evaluation().strategyId());
        assertEquals(HoldoutStatus.POSITIVE_NET_UNCERTIFIED,result.get(0).holdoutStatus());
    }
    @Test void equalNetRanksLowerDrawdownThenStableStrategyId(){
        var result=IntradayResearchShortlist.select(batch(Status.COMPLETE_UNCERTIFIED,
                e("C",40,5,9,20,1),e("B",40,5,2,20,1),e("A",40,5,2,20,1)),10,30,10);
        assertEquals(List.of("A","B","C"),result.stream().map(x->x.evaluation().strategyId()).toList());
        assertEquals(List.of(1,2,3),result.stream().map(IntradayResearchShortlist.Candidate::developmentRank).toList());
    }
    @Test void failedBatchAndWeakenedSampleLimitsAreRejected(){
        var ok=batch(Status.COMPLETE_UNCERTIFIED);
        assertThrows(IllegalArgumentException.class,()->IntradayResearchShortlist.select(batch(Status.INCOMPLETE_DATA),5,30,10));
        assertThrows(IllegalArgumentException.class,()->IntradayResearchShortlist.select(ok,11,30,10));
        assertThrows(IllegalArgumentException.class,()->IntradayResearchShortlist.select(ok,5,29,10));
        assertThrows(IllegalArgumentException.class,()->IntradayResearchShortlist.select(ok,5,30,9));
        assertTrue(IntradayResearchShortlist.select(ok,5,30,10).isEmpty());
    }
}
