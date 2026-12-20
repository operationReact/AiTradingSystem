package in.aitradingsystem.tradingrooms;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MindOptionPreparedHypothesesTest {
    @Test void regimeSelectsMatchingStructuresWithoutContextOrEventStrategies() {
        var range = MindOptionPreparedHypotheses.forRegime("RANGE");
        assertEquals(8, range.size());
        assertTrue(range.contains("strategy.STR-196"), "iron condor fits a range");
        assertFalse(range.contains("strategy.STR-181"));
        assertTrue(MindOptionPreparedHypotheses.forRegime("TREND_UP").contains("strategy.STR-181"));
        assertTrue(MindOptionPreparedHypotheses.forRegime("UNCLASSIFIED").isEmpty());
        assertTrue(MindOptionPreparedHypotheses.forRegime(null).isEmpty());
        for (var r : new String[]{"RANGE", "TREND_UP", "TREND_DOWN", "EXPANSION"})
            for (var id : MindOptionPreparedHypotheses.forRegime(r)) {
                assertFalse(MindOptionStrategyResearch.CONTEXT.contains(id));
                assertNotEquals(MindOptionIvRankExecution.ID, id);
                assertNotEquals(MindOptionEventForward.ID, id);
            }
    }
}
