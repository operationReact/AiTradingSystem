package in.aitradingsystem.tradingrooms;
import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionResearchAnalyticsTest {
    private static TrendlyneResearchVerdict.Verdict verdict(TrendlyneResearchVerdict.Effect effect){
        return new TrendlyneResearchVerdict.Verdict(TrendlyneResearchVerdict.Horizon.INTRADAY,effect,List.of("x"),List.of(),
            LocalDate.of(2026,12,17),1L);
    }

    @Test void trendlyneCautionVetoesOnlyBullishStockOptionEntries(){
        var caution=verdict(TrendlyneResearchVerdict.Effect.CAUTION);
        var blocked=MindOptionTrendlyneGate.decide("strategy.STR-183",true,caution);
        assertTrue(blocked.block());assertEquals("TRENDLYNE_CAUTION_FOR_BULLISH_STOCK_OPTION",blocked.reason());
        assertFalse(MindOptionTrendlyneGate.decide("strategy.STR-184",true,caution).block(),"not used as a bearish signal");
        assertFalse(MindOptionTrendlyneGate.decide("strategy.STR-196",true,caution).block());
        assertEquals("NOT_APPLICABLE",MindOptionTrendlyneGate.decide("strategy.STR-183",false,caution).effect());
        var missing=MindOptionTrendlyneGate.decide("strategy.STR-183",true,null);
        assertFalse(missing.block());assertEquals("MISSING",missing.effect());
        assertEquals("SUPPORTS",MindOptionTrendlyneGate.decide("strategy.STR-181",true,verdict(TrendlyneResearchVerdict.Effect.SUPPORTS)).effect());
    }

    @Test void performanceIsSplitByEntryRegimeAndIncludesSlippage(){
        var t=Instant.parse("2026-12-01T05:00:00Z");
        var rows=List.of(
            new MindOptionStrategyAnalytics.Outcome("s",100,1000,5,t,"RANGE",30),
            new MindOptionStrategyAnalytics.Outcome("s",-50,1000,5,t.plusSeconds(1),"TREND_UP",20),
            new MindOptionStrategyAnalytics.Outcome("s",70,1000,5,t.plusSeconds(2),"RANGE",10),
            new MindOptionStrategyAnalytics.Outcome("s",10,1000,5,t.plusSeconds(3)));
        var split=MindOptionStrategyAnalytics.byRegime(rows);
        assertEquals(List.of("RANGE","TREND_UP","UNRECORDED"),split.stream().map(MindOptionStrategyAnalytics.Metrics::regime).toList());
        assertEquals(170,split.getFirst().netPnlPaise());assertEquals(40,split.getFirst().slippagePaise());
        assertEquals(60,MindOptionStrategyAnalytics.compute(rows).getFirst().slippagePaise());
    }

    @Test void advisoryAllocationKeepsExplorationUntilASampleIsProven(){
        var t=Instant.parse("2026-12-01T05:00:00Z");
        var rows=new ArrayList<MindOptionStrategyAnalytics.Outcome>();
        for(int i=0;i<MindOptionStrategyAnalytics.MIN_SAMPLE;i++)
            rows.add(new MindOptionStrategyAnalytics.Outcome("proven",i%3==0?-40:100,1000,1,t.plusSeconds(i)));
        rows.add(new MindOptionStrategyAnalytics.Outcome("new",500,1000,1,t));
        var weights=MindOptionStrategyAnalytics.advisoryAllocation(MindOptionStrategyAnalytics.compute(rows));
        assertEquals(1.0,weights.stream().mapToDouble(MindOptionStrategyAnalytics.Allocation::weight).sum(),1e-9);
        var proven=weights.stream().filter(w->w.strategyId().equals("proven")).findFirst().orElseThrow();
        var fresh=weights.stream().filter(w->w.strategyId().equals("new")).findFirst().orElseThrow();
        assertEquals("RISK_ADJUSTED_SAMPLE",proven.basis());
        assertEquals("EXPLORATION_FLOOR",fresh.basis(),"one big win is not a proven strategy");
        assertTrue(proven.weight()>fresh.weight());
        assertTrue(MindOptionStrategyAnalytics.advisoryAllocation(List.of()).isEmpty());
    }

    @Test void halfSpreadIsTheCostOfCrossingToTheExecutableSide(){
        var leg=new FnoBasketPayoff.Leg("k","CE",BigDecimal.valueOf(24000),-65,BigDecimal.valueOf(100),new BigDecimal("101.50"));
        assertEquals(4875,MindOptionBasketService.halfSpread(leg),"0.75 x 65 units = Rs 48.75");
        assertEquals(0,MindOptionBasketService.halfSpread(null));
    }
}
