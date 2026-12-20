package in.aitradingsystem.api;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class MindIdeasReadServiceTest {
    @Test void moreAgreeingStrategiesRankHigherAndTrendlyneAdjusts() {
        assertTrue(MindIdeasReadService.score(3, null, false) > MindIdeasReadService.score(1, null, false));
        assertTrue(MindIdeasReadService.score(2, "SUPPORTS", false) > MindIdeasReadService.score(2, null, false));
        assertTrue(MindIdeasReadService.score(2, "CAUTION", false) < MindIdeasReadService.score(2, null, false));
        assertTrue(MindIdeasReadService.score(3, null, true) < MindIdeasReadService.score(3, null, false));
        assertTrue(MindIdeasReadService.score(9, "SUPPORTS", false) <= 99);
    }

    @Test void statusAndNextStepAreReadable() {
        assertEquals("EXPIRED", MindIdeasReadService.status("EQUITY_INTRADAY", 90, true));
        assertEquals("READY", MindIdeasReadService.status("EQUITY_SWING", 74, false));
        assertEquals("WATCHING", MindIdeasReadService.status("EQUITY_SWING", 50, false));
        assertTrue(MindIdeasReadService.next("EQUITY_INTRADAY", "EXPIRED").contains("next session"));
        assertTrue(MindIdeasReadService.next("EQUITY_SWING", "READY").contains("next market open"));
    }

    @Test void headlineGroupsStrategies() {
        var a = new MindIdeasReadService.StrategyRef("STR-038", "Bollinger band reversion", "");
        var b = new MindIdeasReadService.StrategyRef("STR-041", "Keltner channel reversion", "");
        assertEquals("2 strategies agree on an upmove", MindIdeasReadService.headline(List.of(a, b), "LONG"));
        assertEquals("Bollinger band reversion signal", MindIdeasReadService.headline(List.of(a), "LONG"));
    }

    @Test void glossaryReplacesCodesWithPlainNames() {
        var e = MindStrategyGlossary.of("STR-038");
        assertEquals("Bollinger band reversion", e.name());
        assertFalse(e.plain().isBlank());
        assertEquals("Stochastic momentum", MindStrategyGlossary.of("SWING_STOCHASTIC_MOMENTUM_V1").name());
        assertEquals("Long call", MindStrategyGlossary.of("strategy.STR-181").name());
        assertEquals("Iron condor", MindStrategyGlossary.of("strategy.STR-196").name());
        assertEquals("Call backspread", MindStrategyGlossary.of("experimental.CALL_BACKSPREAD").name());
        assertEquals("Some new rule", MindStrategyGlossary.of("SWING_SOME_NEW_RULE_V1").name());
    }

    @Test void regimeIsReadable() {
        assertEquals("Range-bound market", MindIdeasReadService.regimeText("RANGE"));
        assertEquals("Uptrend", MindIdeasReadService.regimeText("TREND_UP"));
    }
}
