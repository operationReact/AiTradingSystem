package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayStructureVolumeResearchBatch.Pattern.*;
import static in.aitradingsystem.scanner.IntradayStructureVolumeResearchBatch.Direction.*;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayStructureVolumeResearchBatch.Direction;
import in.aitradingsystem.scanner.IntradayStructureVolumeResearchBatch.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayStructureVolumeResearchBatchTest {
    private static final Instant OPEN=Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayStructureVolumeResearchBatch evaluator=new IntradayStructureVolumeResearchBatch();

    @Test void inverseHeadAndShoulders() { positive(HEAD_SHOULDERS,LONG,103,96,117); }
    @Test void ascendingTriangle() { positive(ASCENDING_TRIANGLE,LONG,106,100,118); }
    @Test void descendingTriangle() { positive(DESCENDING_TRIANGLE,SHORT,94,100,82); }
    @Test void marketStructureBreak() { positive(MARKET_STRUCTURE_BREAK,LONG,106,99,120); }
    @Test void fairValueGapRetest() { positive(FAIR_VALUE_GAP,LONG,104,101,110); }
    @Test void fibonacciPullback() { positive(FIBONACCI_PULLBACK,LONG,107,104.5,112); }
    @Test void volumeSpikeConfirmation() { positive(VOLUME_SPIKE,LONG,105,100,115); }
    @Test void onBalanceVolumeTrend() { positive(OBV_TREND,LONG,105,101,113); }
    @Test void accumulationDistribution() { positive(ACCUMULATION_DISTRIBUTION,LONG,104,99,114); }
    @Test void chaikinMoneyFlow() { positive(CHAIKIN_MONEY_FLOW,LONG,104,99,114); }

    @Test void confirmedBearishChartPatterns() {
        positive(HEAD_SHOULDERS,SHORT,97,104,83);
        positive(MARKET_STRUCTURE_BREAK,SHORT,94,101,80);
        positive(FAIR_VALUE_GAP,SHORT,96,99,90);
        positive(FIBONACCI_PULLBACK,SHORT,93,95.5,88);
    }
    @Test void bearishVolumePatterns() {
        positive(VOLUME_SPIKE,SHORT,95,100,85);
        positive(OBV_TREND,SHORT,95,99,87);
        positive(ACCUMULATION_DISTRIBUTION,SHORT,96,101,86);
        positive(CHAIKIN_MONEY_FLOW,SHORT,96,101,86);
    }
    @Test void unequalShouldersAndUnconfirmedRightPivotReject() {
        var b=fixture(HEAD_SHOULDERS);
        b.set(7,candle(7,99,101,98,99,1000));
        absent(HEAD_SHOULDERS,LONG,b);
        b=fixture(HEAD_SHOULDERS);
        b.set(8,candle(8,99,101,95,99,1000));
        absent(HEAD_SHOULDERS,LONG,b);
    }
    @Test void triangleWithoutRisingSupportOrVolumeRejects() {
        var b=fixture(ASCENDING_TRIANGLE);
        b.set(6,candle(6,102,105,95,102,1000));
        absent(ASCENDING_TRIANGLE,LONG,b);
        absent(DESCENDING_TRIANGLE,SHORT,reflect(b));
        b=fixture(ASCENDING_TRIANGLE);
        b.set(9,candle(9,102,107,101,106,1499));
        absent(ASCENDING_TRIANGLE,LONG,b);
    }
    @Test void noFreshStructureBreakRejects() {
        var b=fixture(MARKET_STRUCTURE_BREAK);
        b.set(7,candle(7,103,107,102,105,1000));
        absent(MARKET_STRUCTURE_BREAK,LONG,b);
        b=fixture(MARKET_STRUCTURE_BREAK);
        b.set(4,candle(4,104,111,102,105,1000));
        absent(MARKET_STRUCTURE_BREAK,LONG,b);
    }
    @Test void gapOverlapAndFullMitigationReject() {
        var b=fixture(FAIR_VALUE_GAP);
        b.set(2,candle(2,103,105,100,104,1000));
        absent(FAIR_VALUE_GAP,LONG,b);
        b=fixture(FAIR_VALUE_GAP);
        b.set(3,candle(3,103,103,100,102,1000));
        absent(FAIR_VALUE_GAP,LONG,b);
    }
    @Test void fibonacciRejectsDeepRetracementAndNoConfirmation() {
        var b=fixture(FIBONACCI_PULLBACK);
        b.set(7,candle(7,106,106,103,105,1000));
        absent(FIBONACCI_PULLBACK,LONG,b);
        b=fixture(FIBONACCI_PULLBACK);
        b.set(8,candle(8,105,107,105,106,1000));
        absent(FIBONACCI_PULLBACK,LONG,b);
    }
    @Test void volumeSpikeMustBeFreshAndAtLeastTwiceMean() {
        var b=fixture(VOLUME_SPIKE);
        b.set(11,candle(11,100,105,100,105,1999));
        absent(VOLUME_SPIKE,LONG,b);
        b=fixture(VOLUME_SPIKE);
        b.set(10,candle(10,100,101,99,100,2000));
        b.set(11,candle(11,100,105,100,105,3000));
        absent(VOLUME_SPIKE,LONG,b);
    }
    @Test void obvWithoutPositiveSlopeRejects() {
        var b=fixture(OBV_TREND);
        b.set(11,candle(11,102,106,101,105,1000));
        absent(OBV_TREND,LONG,b);
    }
    @Test void accumulationRequiresPositiveFlowAndPriceBreak() {
        var b=fixture(ACCUMULATION_DISTRIBUTION);
        b.set(11,candle(11,100,108,100,104,1000));
        absent(ACCUMULATION_DISTRIBUTION,LONG,b);
        b=fixture(ACCUMULATION_DISTRIBUTION);
        b.set(10,candle(10,100,105,99,100,1000));
        absent(ACCUMULATION_DISTRIBUTION,LONG,b);
    }
    @Test void chaikinThresholdAndZeroRangeReject() {
        var b=fixture(CHAIKIN_MONEY_FLOW);
        b.set(20,candle(20,100,104,100,104,1000));
        absent(CHAIKIN_MONEY_FLOW,LONG,b);
        b=fixture(CHAIKIN_MONEY_FLOW);
        for(int i=0;i<21;i++) b.set(i,candle(i,100,100,100,100,1000));
        absent(CHAIKIN_MONEY_FLOW,LONG,b);
    }
    @Test void allRulesRejectNonDirectionalSignal() {
        for(var p:Pattern.values()) {
            var b=fixture(p); int n=b.size()-1; var x=b.getLast();
            b.set(n,candle(n,x.close().doubleValue(),x.high().doubleValue(),x.low().doubleValue(),x.close().doubleValue(),x.volume()));
            var d=p.supports(LONG)?LONG:SHORT;
            absent(p,d,d==LONG?b:reflect(b));
        }
    }
    @Test void allRulesRejectStaleIncompleteMissingDuplicateOrZeroVolumeBars() {
        for(var p:Pattern.values()) {
            var d=p.supports(LONG)?LONG:SHORT;
            var raw=fixture(p); var b=d==LONG?raw:reflect(raw); int n=b.size();
            assertTrue(evaluator.evaluate(p,d,context(b,n+1)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                    OPEN.plusSeconds(n*300L-1),b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,context(b.subList(0,n-1),n-1)).isEmpty());
            var missing=new ArrayList<>(b); missing.removeFirst();
            assertTrue(evaluator.evaluate(p,d,context(missing,n)).isEmpty());
            var duplicate=new ArrayList<>(b); duplicate.set(1,duplicate.getFirst());
            absent(p,d,duplicate);
            var zero=new ArrayList<>(b); var x=zero.getFirst();
            zero.set(0,candle(0,x.open().doubleValue(),x.high().doubleValue(),x.low().doubleValue(),x.close().doubleValue(),0));
            absent(p,d,zero);
        }
    }
    @Test void allRulesRejectWrongIdentityOrInterval() {
        for(var p:Pattern.values()) {
            var d=p.supports(LONG)?LONG:SHORT; var raw=fixture(p);
            var b=d==LONG?raw:reflect(raw); var at=OPEN.plusSeconds(b.size()*300L);
            assertTrue(evaluator.evaluate(p,d,new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,b)).isEmpty());
            assertTrue(evaluator.evaluate(p,d,new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,b)).isEmpty());
        }
    }
    @Test void unsupportedDirectionsAndLegacyScannerIsolation() {
        assertTrue(evaluator.evaluate(ASCENDING_TRIANGLE,SHORT,context(fixture(ASCENDING_TRIANGLE),10)).isEmpty());
        assertTrue(evaluator.evaluate(DESCENDING_TRIANGLE,LONG,context(fixture(DESCENDING_TRIANGLE),10)).isEmpty());
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayStructureVolumeResearchBatch.class));
        assertEquals(10,Pattern.values().length);
        assertEquals(10,java.util.Arrays.stream(Pattern.values()).map(Pattern::strategyId).distinct().count());
    }
    @Test void sessionCloseAndNullContextReject() {
        var b=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) b.add(candle(i,100,101,99,100,1000));
        b.add(candle(74,100,105,100,105,2000));
        absent(VOLUME_SPIKE,LONG,b);
        assertTrue(evaluator.evaluate(VOLUME_SPIKE,LONG,null).isEmpty());
        assertTrue(evaluator.evaluate(null,LONG,context(fixture(VOLUME_SPIKE),12)).isEmpty());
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
        var raw=fixture(p); var b=d==LONG?raw:reflect(raw); var ctx=context(b,b.size());
        var o=evaluator.evaluate(p,d,ctx).orElseThrow();
        assertEquals(o,evaluator.evaluatePrepared(p,d,IntradayDirectionalResearchScanner.prepare(ctx)).orElseThrow());
        assertEquals(o,evaluator.evaluate(p,d,ctx).orElseThrow());
        assertEquals(p,o.pattern()); assertEquals(d,o.direction());
        assertEquals(0,BigDecimal.valueOf(entry).compareTo(o.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(stop).compareTo(o.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(target).compareTo(o.hypotheticalTarget()));
        assertTrue(o.reasons().containsAll(List.of(p.strategyId(),"DIRECTION_EXPLICIT","RESEARCH_ONLY")));
    }
    private void absent(Pattern p,Direction d,List<MarketCandle> b) {
        assertTrue(evaluator.evaluate(p,d,context(b,b.size())).isEmpty());
    }

    private static ArrayList<MarketCandle> fixture(Pattern p) {
        var b=new ArrayList<MarketCandle>();
        switch(p) {
            case HEAD_SHOULDERS -> add(b,new double[][]{
                {100,101,99,100},{98,100,96,98},{100,102,98,101},
                {99,101,97,99},{95,98,93,94},{98,101,97,100},
                {100,102,98,101},{98,100,96,98},{100,101,98,100},{101,104,98,103}});
            case ASCENDING_TRIANGLE, DESCENDING_TRIANGLE -> {
                for(int i=0;i<9;i++) b.add(candle(i,102,105,i<3?95:i<6?97:100,102,1000));
                b.add(candle(9,102,107,101,106,1500));
            }
            case MARKET_STRUCTURE_BREAK -> add(b,new double[][]{
                {103,105,102,103},{106,110,103,108},{104,106,101,104},
                {102,104,100,102},{104,105,102,104},{101,104,99,102},
                {102,104,101,103},{103,107,102,106}});
            case FAIR_VALUE_GAP -> add(b,new double[][]{
                {99,100,98,99},{100,104,100,104},{103,105,102,104},
                {103,103,101,102},{102,105,101.5,104}});
            case FIBONACCI_PULLBACK -> add(b,new double[][]{
                {100,101,99,100},{102,103,101,102},{105,106,104,105},
                {108,109,107,108},{110,111,109,110},{109,110,108,109},
                {107,108,106,107},{105,106,104.5,105},{105.5,108,105,107}});
            case VOLUME_SPIKE -> {
                for(int i=0;i<11;i++) b.add(candle(i,100,101,99,100,1000));
                b.add(candle(11,100,105,100,105,2000));
            }
            case OBV_TREND -> {
                double[] closes={100,101,102,103,104,105,104,103,104,103,102};
                for(int i=0;i<closes.length;i++) {
                    double x=closes[i]; b.add(candle(i,x,x+1,x-1,x,1000));
                }
                b.add(candle(11,102,106,102,105,3000));
            }
            case ACCUMULATION_DISTRIBUTION, CHAIKIN_MONEY_FLOW -> {
                int count=p==ACCUMULATION_DISTRIBUTION?11:20;
                for(int i=0;i<count;i++) b.add(candle(i,100,101,99,100,1000));
                b.add(candle(count,101,104,100,104,p==ACCUMULATION_DISTRIBUTION?1000:3000));
            }
        }
        return b;
    }
    private static void add(ArrayList<MarketCandle> b,double[][] rows) {
        for(var x:rows) b.add(candle(b.size(),x[0],x[1],x[2],x[3],1000));
    }
    private static ArrayList<MarketCandle> reflect(List<MarketCandle> b) {
        var out=new ArrayList<MarketCandle>();
        for(var x:b) out.add(candle(out.size(),200-x.open().doubleValue(),200-x.low().doubleValue(),
                200-x.high().doubleValue(),200-x.close().doubleValue(),x.volume()));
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
                auditFixture(HEAD_SHOULDERS,LONG,103,96,117),
                auditFixture(ASCENDING_TRIANGLE,LONG,106,100,118),
                auditFixture(DESCENDING_TRIANGLE,SHORT,94,100,82),
                auditFixture(MARKET_STRUCTURE_BREAK,LONG,106,99,120),
                auditFixture(FAIR_VALUE_GAP,LONG,104,101,110),
                auditFixture(FIBONACCI_PULLBACK,LONG,107,104.5,112),
                auditFixture(VOLUME_SPIKE,LONG,105,100,115),
                auditFixture(OBV_TREND,LONG,105,101,113),
                auditFixture(ACCUMULATION_DISTRIBUTION,LONG,104,99,114),
                auditFixture(CHAIKIN_MONEY_FLOW,LONG,104,99,114),
                auditFixture(HEAD_SHOULDERS,SHORT,97,104,83),
                auditFixture(MARKET_STRUCTURE_BREAK,SHORT,94,101,80),
                auditFixture(FAIR_VALUE_GAP,SHORT,96,99,90),
                auditFixture(FIBONACCI_PULLBACK,SHORT,93,95.5,88),
                auditFixture(VOLUME_SPIKE,SHORT,95,100,85),
                auditFixture(OBV_TREND,SHORT,95,99,87),
                auditFixture(ACCUMULATION_DISTRIBUTION,SHORT,96,101,86),
                auditFixture(CHAIKIN_MONEY_FLOW,SHORT,96,101,86));
    }

    private IntradayAllStrategyReferenceAuditTest.Case auditFixture(Pattern p,Direction d,double entry,double stop,double target){
        var raw=fixture(p);var bars=d==LONG?raw:reflect(raw);
        return IntradayAllStrategyReferenceAuditTest.Case.of(p.strategyId(),IntradayDirectionalResearchScanner.Direction.valueOf(d.name()),context(bars,bars.size()),entry,stop,target);
    }
}
