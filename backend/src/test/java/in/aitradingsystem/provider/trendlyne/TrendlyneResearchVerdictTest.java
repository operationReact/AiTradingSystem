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

    @Test void multibaggerNeedsAllFourQualityChecks() {
        var all = m("roeaave3", 25, "debtcea", 0.1, "pitroskif", 7, "tldurabilitymetric", 70, "tlvaluationmetric", 45);
        assertEquals(Effect.SUPPORTS, TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, all, TODAY, TODAY).effect());
        var oneMiss = new HashMap<>(all); oneMiss.put("pitroskif", new BigDecimal("5"));
        var neutral = TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, oneMiss, TODAY, TODAY);
        assertEquals(Effect.NEUTRAL, neutral.effect());
        assertTrue(neutral.reasons().getFirst().contains("Piotroski"));
        var twoMiss = new HashMap<>(oneMiss); twoMiss.put("debtcea", new BigDecimal("3"));
        assertEquals(Effect.CAUTION, TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER, twoMiss, TODAY, TODAY).effect());
    }

    @Test void missingQualityMetricCannotBecomeSupport() {
        var partial=m("roeaave3",25,"debtcea",0.1,"pitroskif",7,"tlvaluationmetric",45);
        assertEquals(Effect.MISSING,TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER,partial,TODAY,TODAY).effect());
        assertEquals(Effect.MISSING,TrendlyneResearchVerdict.evaluate(Horizon.MULTIBAGGER,partial,TODAY.plusDays(1),TODAY).effect());
    }
    @Test void tooFewMetricsIsMissing() {
        assertEquals(Effect.MISSING, TrendlyneResearchVerdict.evaluate(Horizon.POSITIONAL,
            m("tldurabilitymetric", 70), TODAY, TODAY).effect());
    }
}
