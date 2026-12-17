package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayPriceActionResearchBatch.Pattern.*;
import static in.aitradingsystem.scanner.IntradayPriceActionResearchBatch.Direction.*;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayPriceActionResearchBatch.Direction;
import in.aitradingsystem.scanner.IntradayPriceActionResearchBatch.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayPriceActionResearchBatchTest {
    private static final Instant OPEN=Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayPriceActionResearchBatch evaluator=new IntradayPriceActionResearchBatch();

    @Test void supportBounce() { positive(SUPPORT_RESISTANCE_BOUNCE,LONG,100.5,99,103.5); }
    @Test void resistanceBreak() { positive(SUPPORT_RESISTANCE_BREAK,LONG,103,100,109); }
    @Test void insideBarBreak() { positive(INSIDE_BAR,LONG,106,98,122); }
    @Test void bullishEngulfing() { positive(ENGULFING,LONG,105,99,117); }
    @Test void hammerReversal() { positive(HAMMER_REVERSAL,LONG,102,96,114); }
    @Test void shootingStar() { positive(SHOOTING_STAR,SHORT,98,104,86); }
    @Test void morningStar() { positive(MORNING_STAR,LONG,102,96,114); }
    @Test void eveningStar() { positive(EVENING_STAR,SHORT,98,104,86); }
    @Test void contextualDoji() { positive(DOJI_CONTEXT,LONG,104,97,118); }
    @Test void doubleBottom() { positive(DOUBLE_TOP_BOTTOM,LONG,106,95,128); }

    @Test void resistanceBounceAndSupportBreakHaveExplicitShortDirection() {
        positive(SUPPORT_RESISTANCE_BOUNCE,SHORT,99.5,101,96.5);
        positive(SUPPORT_RESISTANCE_BREAK,SHORT,97,100,91);
    }
    @Test void bearishInsideBarAndEngulfingHaveExplicitShortDirection() {
        positive(INSIDE_BAR,SHORT,94,102,78);
        positive(ENGULFING,SHORT,95,101,83);
    }
    @Test void bearishDojiAndDoubleTopHaveExplicitShortDirection() {
        positive(DOJI_CONTEXT,SHORT,96,103,82);
        positive(DOUBLE_TOP_BOTTOM,SHORT,94,105,72);
    }

    @Test void supportUndercutRejectsBounce() {
        var b=fixture(SUPPORT_RESISTANCE_BOUNCE);
        b.set(10,candle(10,99.5,102,98,100.5,1000));
        absent(SUPPORT_RESISTANCE_BOUNCE,LONG,b);
    }
    @Test void lowVolumeRejectsBreakout() {
        var b=fixture(SUPPORT_RESISTANCE_BREAK);
        b.set(11,candle(11,100,104,100,103,1499));
        absent(SUPPORT_RESISTANCE_BREAK,LONG,b);
    }
    @Test void equalBoundaryRejectsInsideBar() {
        var b=fixture(INSIDE_BAR);
        b.set(1,candle(1,100,105,98,101,1000));
        absent(INSIDE_BAR,LONG,b);
    }
    @Test void incompleteEngulfingBodyRejects() {
        var b=fixture(ENGULFING);
        b.set(3,candle(3,101,106,99,105,1000));
        absent(ENGULFING,LONG,b);
    }
    @Test void inadequateLowerWickRejectsHammer() {
        var b=fixture(HAMMER_REVERSAL);
        b.set(3,candle(3,99,100.5,98,100,1000));
        absent(HAMMER_REVERSAL,LONG,b);
    }
    @Test void inadequateUpperWickRejectsShootingStar() {
        var b=fixture(SHOOTING_STAR);
        b.set(3,candle(3,99,100.5,98,100,1000));
        absent(SHOOTING_STAR,SHORT,reflect(b));
    }
    @Test void largeMiddleBodyRejectsMorningStar() {
        var b=fixture(MORNING_STAR);
        b.set(3,candle(3,97,100,96,99.5,1000));
        absent(MORNING_STAR,LONG,b);
    }
    @Test void largeMiddleBodyRejectsEveningStar() {
        var b=fixture(EVENING_STAR);
        b.set(3,candle(3,97,100,96,99.5,1000));
        absent(EVENING_STAR,SHORT,reflect(b));
    }
    @Test void nonDojiBodyRejectsContextualReversal() {
        var b=fixture(DOJI_CONTEXT);
        b.set(3,candle(3,98,103,97,102,1000));
        absent(DOJI_CONTEXT,LONG,b);
    }
    @Test void mismatchedPivotLowsRejectDoubleBottom() {
        var b=fixture(DOUBLE_TOP_BOTTOM);
        b.set(5,candle(5,97,100,93,96,1000));
        absent(DOUBLE_TOP_BOTTOM,LONG,b);
        absent(DOUBLE_TOP_BOTTOM,SHORT,reflect(b));
    }

    @Test void allRulesRejectUnconfirmedSignalBody() {
        for(var p:Pattern.values()) {
            var b=fixture(p);
            int last=b.size()-1;
            var x=b.getLast();
            b.set(last,candle(last,x.close().doubleValue(),x.high().doubleValue(),
                    x.low().doubleValue(),x.close().doubleValue(),x.volume()));
            Direction d=p.supports(LONG)?LONG:SHORT;
            absent(p,d,d==LONG?b:reflect(b));
        }
    }
    @Test void allRulesRejectInvalidSessionInputs() {
        for(var p:Pattern.values()) {
            Direction d=p.supports(LONG)?LONG:SHORT;
            var raw=fixture(p);
            var b=d==LONG?raw:reflect(raw);
            int count=b.size();
            assertTrue(evaluator.evaluate(p,d,context(b,count+1)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                    OPEN.plusSeconds(count*300L-1),b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,context(b.subList(0,count-1),count-1)).isEmpty());
            var gap=new ArrayList<>(b); gap.remove(0);
            assertTrue(evaluator.evaluate(p,d,context(gap,count)).isEmpty());
            var duplicate=new ArrayList<>(b); duplicate.set(1,duplicate.getFirst());
            absent(p,d,duplicate);
            var zero=new ArrayList<>(b); var x=zero.getFirst();
            zero.set(0,candle(0,x.open().doubleValue(),x.high().doubleValue(),x.low().doubleValue(),
                    x.close().doubleValue(),0));
            absent(p,d,zero);
            var at=OPEN.plusSeconds(count*300L);
            assertTrue(evaluator.evaluate(p,d,new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,b)).isEmpty());
        }
    }
    @Test void unsupportedDirectionsAndNullInputsAbstain() {
        assertTrue(evaluator.evaluate(HAMMER_REVERSAL,SHORT,context(fixture(HAMMER_REVERSAL),5)).isEmpty());
        assertTrue(evaluator.evaluate(SHOOTING_STAR,LONG,context(fixture(SHOOTING_STAR),5)).isEmpty());
        assertTrue(evaluator.evaluate(MORNING_STAR,SHORT,context(fixture(MORNING_STAR),5)).isEmpty());
        assertTrue(evaluator.evaluate(EVENING_STAR,LONG,context(fixture(EVENING_STAR),5)).isEmpty());
        assertTrue(evaluator.evaluate(null,LONG,context(fixture(DOJI_CONTEXT),5)).isEmpty());
        assertTrue(evaluator.evaluate(DOJI_CONTEXT,null,context(fixture(DOJI_CONTEXT),5)).isEmpty());
        assertTrue(evaluator.evaluate(DOJI_CONTEXT,LONG,null).isEmpty());
    }
    @Test void closeOfSessionAbstainsEvenWithValidPattern() {
        var b=new ArrayList<MarketCandle>();
        for(int i=0;i<72;i++) b.add(candle(i,100,101,99,100,1000));
        b.add(candle(72,100,105,95,100,1000));
        b.add(candle(73,100,103,98,101,1000));
        b.add(candle(74,102,107,100,106,1000));
        absent(INSIDE_BAR,LONG,b);
    }
    @Test void directionTypedObservationsCannotEnterLegacyScanner() {
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayPriceActionResearchBatch.class));
        assertEquals(10,Pattern.values().length);
        assertEquals(10,java.util.Arrays.stream(Pattern.values()).map(Pattern::strategyId).distinct().count());
    }

    @Test void preparedPathMatchesPublicValidationForEveryPatternDirectionAndPrefix() {
        for(var pattern:Pattern.values()) {
            var raw=fixture(pattern);
            for(var bars:List.of(raw,reflect(raw))) {
                for(int count=1;count<=bars.size();count++) {
                    var ctx=context(bars.subList(0,count),count);
                    var prepared=IntradayDirectionalResearchScanner.prepare(ctx);
                    assertNotNull(prepared);
                    for(var direction:Direction.values()) {
                        assertEquals(evaluator.evaluate(pattern,direction,ctx),
                                evaluator.evaluatePrepared(pattern,direction,prepared),
                                pattern+" "+direction+" prefix="+count);
                    }
                }
            }
        }
    }

    @Test void preparedPathRejectsInvalidIdentityGapsAndStaleCandles() {
        for(var pattern:Pattern.values()) {
            var raw=fixture(pattern);
            var direction=pattern.supports(LONG)?LONG:SHORT;
            var bars=direction==LONG?raw:reflect(raw);
            var wrong=new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                    OPEN.plusSeconds(bars.size()*300L),bars);
            var gap=new ArrayList<>(bars); gap.removeFirst();
            for(var invalid:List.of(wrong,context(gap,bars.size()),context(bars,bars.size()+1))) {
                assertNull(IntradayDirectionalResearchScanner.prepare(invalid));
                assertTrue(evaluator.evaluatePrepared(pattern,direction,
                        IntradayDirectionalResearchScanner.prepare(invalid)).isEmpty());
            }
        }
    }

    private void positive(Pattern p,Direction d,double entry,double stop,double target) {
        var raw=fixture(p); var bars=d==LONG?raw:reflect(raw);
        var ctx=context(bars,bars.size());
        var o=evaluator.evaluate(p,d,ctx).orElseThrow();
        assertEquals(o,evaluator.evaluatePrepared(p,d,IntradayDirectionalResearchScanner.prepare(ctx)).orElseThrow());
        assertEquals(o,evaluator.evaluate(p,d,ctx).orElseThrow());
        assertEquals(p,o.pattern()); assertEquals(d,o.direction());
        assertEquals(0,BigDecimal.valueOf(entry).compareTo(o.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(stop).compareTo(o.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(target).compareTo(o.hypotheticalTarget()));
        assertTrue(o.reasons().containsAll(List.of(p.strategyId(),"DIRECTION_EXPLICIT","RESEARCH_ONLY")));
    }
    private void absent(Pattern p,Direction d,List<MarketCandle> bars) {
        assertTrue(evaluator.evaluate(p,d,context(bars,bars.size())).isEmpty());
    }

    private static ArrayList<MarketCandle> fixture(Pattern p) {
        var b=new ArrayList<MarketCandle>();
        switch(p) {
            case SUPPORT_RESISTANCE_BOUNCE -> {
                for(int i=0;i<10;i++) b.add(candle(i,100,101,99,100,1000));
                b.add(candle(10,99.5,102,99,100.5,1000));
            }
            case SUPPORT_RESISTANCE_BREAK -> {
                for(int i=0;i<11;i++) b.add(candle(i,100,101,99,100,1000));
                b.add(candle(11,100,104,100,103,1500));
            }
            case INSIDE_BAR -> add(b,new double[][]{{100,105,95,100},{100,103,98,101},{102,107,100,106}});
            case ENGULFING -> add(b,new double[][]{{105,106,104,105},{103,104,102,103},{103,104,99,100},{100,106,99,105}});
            case HAMMER_REVERSAL, SHOOTING_STAR -> add(b,new double[][]{{105,106,104,105},{103,104,102,103},{101,102,100,101},{99,100.5,96,100},{100,103,99,102}});
            case MORNING_STAR, EVENING_STAR -> add(b,new double[][]{{105,106,104,105},{103,104,102,103},{103,104,97,98},{97.5,98.5,96,97.5},{98,104,97,102}});
            case DOJI_CONTEXT -> add(b,new double[][]{{105,106,104,105},{103,104,102,103},{101,102,100,101},{100,103,97,100},{101,105,99,104}});
            case DOUBLE_TOP_BOTTOM -> add(b,new double[][]{{100,102,99,100},{97,100,95,96},{99,101,98,100},{103,105,100,104},{100,102,98,100},{97,100,95,96},{100,102,98,101},{102,107,100,106}});
        }
        return b;
    }
    private static void add(ArrayList<MarketCandle> b,double[][] rows) {
        for(var x:rows) b.add(candle(b.size(),x[0],x[1],x[2],x[3],1000));
    }
    // Reflection around 100 reverses the pattern for short-side fixtures.
    private static ArrayList<MarketCandle> reflect(List<MarketCandle> bars) {
        var out=new ArrayList<MarketCandle>();
        for(var b:bars) out.add(candle(out.size(),200-b.open().doubleValue(),200-b.low().doubleValue(),
                200-b.high().doubleValue(),200-b.close().doubleValue(),b.volume()));
        return out;
    }
    private static ScanContext context(List<MarketCandle> b,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),b);
    }
    private static MarketCandle candle(int i,double o,double h,double l,double c,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,
                BigDecimal.valueOf(o),BigDecimal.valueOf(h),BigDecimal.valueOf(l),BigDecimal.valueOf(c),
                volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    java.util.List<IntradayAllStrategyReferenceAuditTest.Case> auditCases() {
        return java.util.List.of(
                auditFixture(SUPPORT_RESISTANCE_BOUNCE,LONG,100.5,99,103.5),
                auditFixture(SUPPORT_RESISTANCE_BREAK,LONG,103,100,109),
                auditFixture(INSIDE_BAR,LONG,106,98,122),
                auditFixture(ENGULFING,LONG,105,99,117),
                auditFixture(HAMMER_REVERSAL,LONG,102,96,114),
                auditFixture(SHOOTING_STAR,SHORT,98,104,86),
                auditFixture(MORNING_STAR,LONG,102,96,114),
                auditFixture(EVENING_STAR,SHORT,98,104,86),
                auditFixture(DOJI_CONTEXT,LONG,104,97,118),
                auditFixture(DOUBLE_TOP_BOTTOM,LONG,106,95,128),
                auditFixture(SUPPORT_RESISTANCE_BOUNCE,SHORT,99.5,101,96.5),
                auditFixture(SUPPORT_RESISTANCE_BREAK,SHORT,97,100,91),
                auditFixture(INSIDE_BAR,SHORT,94,102,78),
                auditFixture(ENGULFING,SHORT,95,101,83),
                auditFixture(DOJI_CONTEXT,SHORT,96,103,82),
                auditFixture(DOUBLE_TOP_BOTTOM,SHORT,94,105,72));
    }

    private IntradayAllStrategyReferenceAuditTest.Case auditFixture(Pattern p,Direction d,double entry,double stop,double target){
        var raw=fixture(p);var bars=d==LONG?raw:reflect(raw);
        return IntradayAllStrategyReferenceAuditTest.Case.of(p.strategyId(),IntradayDirectionalResearchScanner.Direction.valueOf(d.name()),context(bars,bars.size()),entry,stop,target);
    }
}
