package in.aitradingsystem.provider.trendlyne;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneRequestPlannerTest {
    private List<String> identifiers(String prefix, int count) {
        return IntStream.range(0,count).mapToObj(i -> prefix+i).toList();
    }
    @Test void covers1500StocksWith150CallsFor50Parameters() {
        var result = TrendlyneRequestPlanner.plan(identifiers("S",1500), identifiers("P",50),
            TrendlyneRequestPlanner.budget(TrendlyneRequestPlanner.Plan.PRO,0,0,0));
        assertEquals(150,result.totalRequired());
        assertEquals(150,result.batches().size());
        assertEquals(0,result.deferred());
        assertTrue(result.batches().stream().allMatch(b -> b.stocks().size()==10 && b.parameters().size()==50));
    }
    @Test void splitsBothDimensionsAndDeduplicates() {
        var stocks = new java.util.ArrayList<>(identifiers("S",11));
        stocks.add("S0");
        var result = TrendlyneRequestPlanner.plan(stocks, identifiers("P",51),
            new TrendlyneRequestPlanner.Budget(10,10,0));
        assertEquals(4,result.totalRequired());
        assertEquals(4,result.batches().size());
        assertEquals(List.of("S10"),result.batches().get(3).stocks());
        assertEquals(List.of("P50"),result.batches().get(3).parameters());
    }
    @Test void honorsMonthlyCapAndPreservesReserve() {
        var result = TrendlyneRequestPlanner.plan(identifiers("S",100),List.of("P"),
            TrendlyneRequestPlanner.budget(TrendlyneRequestPlanner.Plan.PRO,10,1995,2));
        assertEquals(3,result.batches().size());
        assertEquals(7,result.deferred());
    }
    @Test void honorsDailyCapAndStopsWhenExhausted() {
        var budget = TrendlyneRequestPlanner.budget(TrendlyneRequestPlanner.Plan.PRO,400,500,0);
        var result = TrendlyneRequestPlanner.plan(List.of("S"),List.of("P"),budget);
        assertTrue(result.batches().isEmpty());
        assertEquals(1,result.deferred());
    }
    @Test void supportsMaxPlanAndRejectsInconsistentUsage() {
        assertEquals(1000,TrendlyneRequestPlanner.budget(TrendlyneRequestPlanner.Plan.MAX,0,0,0).available());
        assertThrows(IllegalArgumentException.class, () ->
            TrendlyneRequestPlanner.budget(TrendlyneRequestPlanner.Plan.PRO,10,5,0));
    }
}
