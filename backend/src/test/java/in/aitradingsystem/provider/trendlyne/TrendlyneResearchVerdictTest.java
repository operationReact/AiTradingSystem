package in.aitradingsystem.provider.trendlyne;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Effect;
import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Horizon;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TrendlyneResearchVerdictTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 18);

    static Map<String, BigDecimal> m(Object... kv) {
        var out = new HashMap<String, BigDecimal>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], new BigDecimal(kv[i + 1].toString()));
        return out;
    }

    @Test void noEvidenceIsMissingNeverAGuess() {
        var v = TrendlyneResearchVerdict.evaluate(Horizon.SWING, Map.of(), null, TODAY);
        assertEquals(Effect.MISSING, v.effect());
        assertFalse(v.missing().isEmpty());
    }

    @Test void staleEvidenceIsMissing() {
        var v = TrendlyneResearchVerdict.evaluate(Horizon.SWING,
            m("tldurabilitymetric", 70, "absscore", 60, "debtcea", 0, "rsi", 50), TODAY.minusDays(6), TODAY);
        assertEquals(Effect.MISSING, v.effect());
        assertEquals(6L, v.ageDays());
    }

    @Test void swingSupportsAndCautions() {
        assertEquals(Effect.SUPPORTS, TrendlyneResearchVerdict.evaluate(Horizon.SWING,
            m("tldurabilitymetric", 70, "absscore", 60, "debtcea", 0.2, "rsi", 55), TODAY, TODAY).effect());
        var caution = TrendlyneResearchVerdict.evaluate(Horizon.SWING,
            m("tldurabilitymetric", 20, "absscore", 60, "debtcea", 0.2, "rsi", 55), TODAY.minusDays(1), TODAY);
        assertEquals(Effect.CAUTION, caution.effect());
        assertTrue(caution.reasons().getFirst().contains("Low durability"));
        assertEquals(1L, caution.ageDays());
    }

    @Test void intradayFlagsOverboughtAndWeakMomentum() {
        var v = TrendlyneResearchVerdict.evaluate(Horizon.INTRADAY,
            m("absscore", 30, "rsi", 80, "tldurabilitymetric", 60), TODAY, TODAY);
        assertEquals(Effect.CAUTION, v.effect());
        assertEquals(2, v.reasons().size());
    }

    @Test void multibaggerNeedsSmallCapAndQualityGrowthChecks() {
        var all = m("mcapq", 800, "roeaave3", 25, "debtcea", 0.1, "pitroskif", 7, "rev3a", 30, "ni3a", 40);
        var pass = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, all, TODAY, TODAY);
        assertEquals(Effect.SUPPORTS, pass.effect());
        assertTrue(pass.reasons().getFirst().startsWith("micro cap ₹800 Cr"));
        var oneMiss = new HashMap<>(all); oneMiss.put("pitroskif", new BigDecimal("5"));
        var neutral = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, oneMiss, TODAY, TODAY);
        assertEquals(Effect.NEUTRAL, neutral.effect());
        assertTrue(neutral.reasons().getFirst().contains("Piotroski"));
        var twoMiss = new HashMap<>(oneMiss); twoMiss.put("ni3a", new BigDecimal("3"));
        assertEquals(Effect.CAUTION, TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, twoMiss, TODAY, TODAY).effect());
    }

    @Test void youngSmeCompanyIsJudgedOnOneYearGrowth() {
        var sme = m("mcapq", 340, "roeaave3", 22, "debtcea", 0.05, "pitroskif", 6, "rev1a", 48,
            TrendlyneStockSnapshotService.SME_BOARD_FLAG, 1);
        var v = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, sme, TODAY, TODAY);
        assertEquals(Effect.SUPPORTS, v.effect());
        assertTrue(v.reasons().getFirst().startsWith("SME board · nano cap ₹340 Cr · under 3 years"));
        var slow = new HashMap<>(sme); slow.put("rev1a", new BigDecimal("5"));
        assertEquals(Effect.NEUTRAL, TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, slow, TODAY, TODAY).effect());
    }

    @Test void companyWithoutAnyGrowthFiguresIsListedButNeverPasses() {
        var sme = m("mcapq", 175, "roeaave3", 44, "debtcea", 0.2, "pitroskif", 7);
        var v = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, sme, TODAY, TODAY);
        assertEquals(Effect.NEUTRAL, v.effect());
        assertTrue(v.reasons().getFirst().contains("growth figures not published yet"));
    }

    @Test void largerCompaniesAreNeverMultibaggerCandidates() {
        var big = m("mcapq", 444495, "roeaave3", 30, "debtcea", 0.1, "pitroskif", 8, "rev3a", 22, "ni3a", 22);
        var v = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, big, TODAY, TODAY);
        assertEquals(Effect.CAUTION, v.effect());
        assertTrue(v.reasons().getFirst().contains("large cap"));
        assertEquals("NANO", TrendlyneResearchVerdict.sizeClass(new BigDecimal("177")));
        assertEquals("MICRO", TrendlyneResearchVerdict.sizeClass(new BigDecimal("5000")));
        assertEquals("SMALL", TrendlyneResearchVerdict.sizeClass(new BigDecimal("5001")));
    }

    @Test void missingQualityMetricCannotBecomeSupport() {
        var partial=m("mcapq",300,"roeaave3",25,"pitroskif",7,"rev3a",30,"ni3a",40);
        assertEquals(Effect.MISSING,TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER,partial,TODAY,TODAY).effect());
        var unknownSize=m("roeaave3",25,"debtcea",0.1,"pitroskif",7,"rev3a",30,"ni3a",40);
        assertEquals(Effect.MISSING,TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER,unknownSize,TODAY,TODAY).effect());
        assertEquals(Effect.MISSING,TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER,partial,TODAY.plusDays(1),TODAY).effect());
    }
    @Test void tooFewMetricsIsMissing() {
        assertEquals(Effect.MISSING, TrendlyneResearchVerdict.evaluate(Horizon.POSITIONAL,
            m("tldurabilitymetric", 70), TODAY, TODAY).effect());
    }
}
