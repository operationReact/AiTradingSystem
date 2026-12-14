package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneMindEnrichmentPlanTest {
    private static final Instant NOW=Instant.parse("2026-12-14T05:00:00Z");
    private static MindEnrichmentPriority.Snapshot snapshot(int n){
        return new MindEnrichmentPriority.Snapshot(NOW,NOW.minusSeconds(300),1500,n,1500-n,n,0,
            IntStream.rangeClosed(1,n).mapToObj(i -> new MindEnrichmentPriority.Candidate(i,"EQ"+i,1)).toList());
    }
    private static final TrendlyneRequestPlanner.Budget BUDGET=new TrendlyneRequestPlanner.Budget(20,20,0);
    @Test void batchesOnlyMappedStocksAndReusesFreshMetrics(){
        var result=TrendlyneMindEnrichmentPlan.preview(snapshot(4),
            Map.of(1L,"A",2L,"B",3L,"C"),List.of("PE","ROE","PE"),List.of(
                new TrendlyneMindEnrichmentPlan.FreshMetric("A","PE",NOW.minusSeconds(10),NOW.plusSeconds(10)),
                new TrendlyneMindEnrichmentPlan.FreshMetric("B","PE",NOW.minusSeconds(10),NOW.plusSeconds(10)),
                new TrendlyneMindEnrichmentPlan.FreshMetric("C","PE",NOW.minusSeconds(10),NOW),
                new TrendlyneMindEnrichmentPlan.FreshMetric("C","ROE",NOW.plusSeconds(1),NOW.plusSeconds(10))
            ),BUDGET);
        assertEquals(3,result.mappedStocks());
        assertEquals(1,result.unresolvedStocks());
        assertEquals(2,result.reusedMetrics());
        assertEquals(2,result.requiredCalls());
        assertEquals(List.of("A","B"),result.batches().get(0).stocks());
        assertEquals(List.of("ROE"),result.batches().get(0).parameters());
        assertEquals(List.of("PE","ROE"),result.batches().get(1).parameters());
    }
    @Test void batchesTwoHundredStocksWithinTwentyCallsAndHonorsReserve(){
        var codes=new java.util.HashMap<Long,String>();
        for(long i=1;i<=200;i++)codes.put(i,"CODE"+i);
        var result=TrendlyneMindEnrichmentPlan.preview(snapshot(200),codes,List.of("PE"),List.of(),
            new TrendlyneRequestPlanner.Budget(20,20,2));
        assertEquals(20,result.requiredCalls());
        assertEquals(18,result.batches().size());
        assertEquals(2,result.deferredCalls());
    }
    @Test void duplicateCodeIsNotGuessedAndFreshCompleteStockNeedsNoCall(){
        var result=TrendlyneMindEnrichmentPlan.preview(snapshot(3),Map.of(1L,"A",2L,"A",3L,"B"),
            List.of("PE"),List.of(new TrendlyneMindEnrichmentPlan.FreshMetric(
                "B","PE",NOW.minusSeconds(1),NOW.plusSeconds(10))),BUDGET);
        assertEquals(2,result.unresolvedStocks());
        assertEquals(1,result.reusedMetrics());
        assertEquals(0,result.requiredCalls());
    }
}
