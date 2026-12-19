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
