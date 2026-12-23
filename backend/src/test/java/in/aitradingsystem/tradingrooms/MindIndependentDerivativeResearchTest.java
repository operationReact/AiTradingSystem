package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindIndependentDerivativeResearchTest {
    @Test void separateDailyRegimeScaleAndStructureFamilies(){
        var trend=IntStream.range(0,12).mapToObj(i->BigDecimal.valueOf(100+i)).toList();
        assertEquals("TREND_UP",MindAdvancedOptionAnalysisScheduler.classifyDaily(trend));
        assertEquals("RANGE",MindAdvancedOptionAnalysisScheduler.classifyDaily(java.util.Collections.nCopies(12,BigDecimal.valueOf(100))));
        var sideways=java.util.stream.DoubleStream.of(100,101.2,100.1,101.5,99.4,100.8,99.2,100.6,101.4,100.2,99.6,100.5)
            .mapToObj(BigDecimal::valueOf).toList();
        assertEquals("RANGE",MindAdvancedOptionAnalysisScheduler.classifyDaily(sideways));
        var drifting=java.util.stream.DoubleStream.of(100,100.5,100.2,100.7,100.9,100.6,101.1,101.4,101.2,101.6,101.9,102.1)
            .mapToObj(BigDecimal::valueOf).toList();
        assertEquals("TREND_UP",MindAdvancedOptionAnalysisScheduler.classifyDaily(drifting));
        // Mild December 2026-style slide: about -1.8% with several bounces.
        var slide=java.util.stream.DoubleStream.of(100,100.05,99.6,99.2,100,100.04,99.5,99.02,98.99,99.26,98.62,98.18)
            .mapToObj(BigDecimal::valueOf).toList();
        assertEquals("TREND_DOWN",MindAdvancedOptionAnalysisScheduler.classifyDaily(slide));
        var choppy=java.util.stream.DoubleStream.of(100,103,99,103.5,100,103,98.8,102.5,99,103,99.5,102)
            .mapToObj(BigDecimal::valueOf).toList();
        assertEquals("UNCLASSIFIED",MindAdvancedOptionAnalysisScheduler.classifyDaily(choppy));
        assertTrue(MindOptionStrategyResearch.matches("strategy.STR-196","RANGE"));
        assertTrue(MindOptionStrategyResearch.matches("strategy.STR-183","TREND_UP"));
        assertFalse(MindOptionStrategyResearch.matches("strategy.STR-183","RANGE"));
        assertFalse(MindOptionStrategyResearch.matches("strategy.STR-187","TREND_UP"));
        assertEquals(27,MindOptionStrategyResearch.STRATEGIES.size());
    }
    @Test void futuresStatusPreservesBlockAndDoesNotPromoteLiquidityGate(){
        var now=Instant.parse("2026-12-18T05:00:00Z");
        var block=MindFuturesAnalysisScheduler.observation(new FnoFuturesResearchService.StrategyStatus(
            "strategy.STR-175","BLOCKED_DATA","ACCOUNT_FEASIBILITY_CONTEXT_REQUIRED",now,"NONE",0,0,0,"CONTEXT_REQUIRED"),now);
        assertEquals("FUTURES_INTRADAY",block.engine());
        assertEquals("BLOCKED",block.status());
        var pass=MindFuturesAnalysisScheduler.observation(new FnoFuturesResearchService.StrategyStatus(
            "strategy.STR-179","RESEARCH_PASS","LIQUIDITY_PASS",now,"UPSTOX",1,1,0,"OBSERVED"),now);
        assertEquals("NO_TRADE",pass.status());
        assertEquals("NONE",pass.signal());
        var candidate=MindFuturesAnalysisScheduler.observation(new FnoFuturesResearchService.StrategyStatus(
            "strategy.STR-176","RESEARCH_CANDIDATE","MOMENTUM",now,"UPSTOX",1,1,14,"OBSERVED"),now);
        assertEquals("FUTURES_POSITIONAL",candidate.engine());
        assertEquals("RESEARCH_CANDIDATE",candidate.status());
    }
}
