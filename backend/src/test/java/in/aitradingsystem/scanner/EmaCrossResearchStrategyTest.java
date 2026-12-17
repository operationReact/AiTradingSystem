package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmaCrossResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final EmaCrossResearchStrategy strategy = new EmaCrossResearchStrategy();

    @Test void freshCrossIsDeterministicAndResearchOnly() {
        var bars = bars(35, true);
        var context = context(bars, OPEN.plusSeconds(35 * 300L));
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(EmaCrossResearchStrategy.NAME, candidate.strategy());
        assertEquals(0, new BigDecimal("102").compareTo(candidate.referencePrice()));
        assertEquals(0, new BigDecimal("99").compareTo(candidate.suggestedStop()));
        assertEquals(0, new BigDecimal("108").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().contains("RESEARCH_CANDIDATE_ONLY"));
        assertFalse(strategy.descriptor().shortCapable());
        var registry = new StrategyRegistry(List.of(strategy));
        assertSame(strategy, registry.require(strategy.name()).orElseThrow());
    }

    @Test void noCrossOrInsufficientWarmupAbstains() {
        assertTrue(strategy.evaluate(context(bars(35, false), OPEN.plusSeconds(35 * 300L))).isEmpty());
        assertTrue(strategy.evaluate(context(bars(34, true), OPEN.plusSeconds(34 * 300L))).isEmpty());
    }

    @Test void ongoingBullishTrendIsNotAnotherSignal() {
        var bars = bars(35, true);
        bars.add(candle(35, "103"));
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(36 * 300L))).isEmpty());
    }

    @Test void incompleteOrStaleLatestBarAbstains() {
        var bars = bars(35, true);
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(35 * 300L - 1))).isEmpty());
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(36 * 300L))).isEmpty());
    }

    @Test void missingOrDuplicateSessionBarAbstains() {
        var gap = bars(36, true);
        gap.remove(12);
        assertTrue(strategy.evaluate(context(gap, OPEN.plusSeconds(36 * 300L))).isEmpty());
        var duplicate = bars(35, true);
        duplicate.set(12, duplicate.get(11));
        assertTrue(strategy.evaluate(context(duplicate, OPEN.plusSeconds(35 * 300L))).isEmpty());
    }

    @Test void unsupportedVenueOrIntervalAbstains() {
        var bars = bars(35, true);
        var cutoff = OPEN.plusSeconds(35 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", cutoff, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", cutoff, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", cutoff, bars)).isEmpty());
    }

    @Test void marketCloseAndZeroVolumeAbstain() {
        assertTrue(strategy.evaluate(context(bars(75, true), OPEN.plusSeconds(75 * 300L))).isEmpty());
        var bars = bars(35, true);
        var b = bars.getLast();
        bars.set(34, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, OPEN.plusSeconds(35 * 300L))).isEmpty());
    }

    @Test void fixedCoefficientsPreserveLegacyCandidateAcrossAllEligiblePrefixes() {
        int observations=0;
        for(int regime=0;regime<6;regime++) {
            var series=new ArrayList<MarketCandle>();
            for(int i=0;i<74;i++) {
                String price=switch(regime) {
                    case 0 -> i%12<6?"100.0001":"102.0001";
                    case 1 -> BigDecimal.valueOf(10000L+i*13L,2).toPlainString();
                    case 2 -> BigDecimal.valueOf(10000L-i*13L,2).toPlainString();
                    case 3 -> i==34?"102":"100";
                    case 4 -> i%9==0?"99999.99999999999999999":"99999.99999999999999998";
                    default -> i%5==0?"3.140000000001":"3.14";
                };
                series.add(candle(i,price));
                if(i<34)continue;
                var ctx=context(series,OPEN.plusSeconds((i+1)*300L));
                var expected=legacyCandidate(ctx);
                assertEquals(expected,strategy.evaluate(ctx),"regime="+regime+" prefix="+(i+1));
                if(expected.isPresent())observations++;
            }
        }
        assertTrue(observations>0,"fixtures must include positive crossings");
    }

    // Frozen original recurrence; independently calculates alpha each step.
    private static java.util.Optional<ScanCandidate> legacyCandidate(ScanContext ctx) {
        var mc=java.math.MathContext.DECIMAL128;
        var bars=ctx.candles();
        var fast=bars.getFirst().close(); var slow=fast;
        var priorFast=fast; var priorSlow=slow;
        for(int i=1;i<bars.size();i++){
            priorFast=fast; priorSlow=slow;
            fast=legacyEma(fast,bars.get(i).close(),8);
            slow=legacyEma(slow,bars.get(i).close(),21);
        }
        if(priorFast.compareTo(priorSlow)>0||fast.compareTo(slow)<=0)return java.util.Optional.empty();
        var latest=bars.getLast();
        var stop=latest.low().min(bars.get(bars.size()-2).low()).setScale(2,java.math.RoundingMode.DOWN);
        var risk=latest.close().subtract(stop);
        if(stop.signum()<=0||risk.signum()<=0)return java.util.Optional.empty();
        var target=latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2,java.math.RoundingMode.HALF_UP);
        if(target.compareTo(latest.close())<=0)return java.util.Optional.empty();
        double separation=fast.subtract(slow).divide(slow,mc).doubleValue();
        double score=IndicatorMath.clamp01(0.55+Math.min(0.35,separation*20));
        return java.util.Optional.of(new ScanCandidate(ctx.instrumentId(),ctx.tradingSymbol(),ctx.exchange(),
                ctx.interval(),EmaCrossResearchStrategy.NAME,score,latest.close(),stop,target,latest.candleTime(),
                List.of("FRESH_EMA_8_ABOVE_21_CROSS","COMPLETE_SESSION_PREFIX","RESEARCH_CANDIDATE_ONLY")));
    }

    private static BigDecimal legacyEma(BigDecimal prior,BigDecimal price,int period) {
        var mc=java.math.MathContext.DECIMAL128;
        var alpha=BigDecimal.TWO.divide(BigDecimal.valueOf(period+1L),mc);
        return prior.add(price.subtract(prior,mc).multiply(alpha,mc),mc);
    }

    private static ScanContext context(List<MarketCandle> bars, Instant cutoff) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", cutoff, bars);
    }

    private static ArrayList<MarketCandle> bars(int count, boolean cross) {
        var result = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) result.add(candle(i, cross && i == count - 1 ? "102" : "100"));
        return result;
    }

    private static MarketCandle candle(int i, String price) {
        var p = new BigDecimal(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = bars(35, true);
        var context = context(bars, OPEN.plusSeconds(35 * 300L));
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-002",IntradayDirectionalResearchScanner.Direction.LONG,context,new BigDecimal("102"),new BigDecimal("99"),new BigDecimal("108"));
    }
}
