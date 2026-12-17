package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearch.Rule.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearch.Direction.*;
import in.aitradingsystem.scanner.IntradayFinalEntryResearch.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayFinalEntryResearchTest {
    static final Instant OPEN=Instant.parse("2026-10-28T03:45:00Z");
    static final LocalDate PRIOR=LocalDate.parse("2026-10-27");
    private final IntradayFinalEntryResearch e=new IntradayFinalEntryResearch();

    @Test void exactSmaCrossLong() { check(SMA_CROSS,LONG,102,99,108); }
    @Test void exactSmaCrossShort() {
        var b=flat(20);b.add(candle(20,100,100,97,98,1000));
        verify(e.evaluate(SMA_CROSS,SHORT,ctx(b)).orElseThrow(),SMA_CROSS,SHORT,98,101,92);
    }
    @Test void trendShort() { check(TREND_SHORT,SHORT,100,108,84); }
    @Test void bearishBreakdown() { check(BEARISH_BREAKDOWN,SHORT,97,101,89); }
    @Test void failedBreakout() { check(FAILED_BREAKOUT_SHORT,SHORT,98,105,84); }
    @Test void vwapRejection() { check(VWAP_REJECTION_SHORT,SHORT,96,101,86); }
    @Test void bearishMomentum() { check(BEARISH_MOMENTUM_SHORT,SHORT,96,102,84); }
    @Test void overboughtShort() { check(OVERBOUGHT_SHORT_REVERSION,SHORT,115,120,105); }
    @Test void gapDownContinuation() {
        var b=fixture(GAP_DOWN_CONTINUATION);
        verify(e.gapDown(ctx(b),PRIOR,prior()).orElseThrow(),GAP_DOWN_CONTINUATION,SHORT,95,98,89);
        assertTrue(e.evaluate(GAP_DOWN_CONTINUATION,SHORT,ctx(b)).isEmpty());
    }
    @Test void borrowEligibleResearchRequiresEvidence() {
        var b=fixture(BEARISH_BREAKDOWN);var c=ctx(b);
        verify(e.borrowEligibleShort(c,evidence(c,true,100,c.evaluatedAt()),50).orElseThrow(),BORROW_ELIGIBLE_SHORT,SHORT,97,101,89);
        assertTrue(e.evaluate(BORROW_ELIGIBLE_SHORT,SHORT,c).isEmpty());
        assertTrue(e.borrowEligibleShort(c,null,50).isEmpty());
        assertTrue(e.borrowEligibleShort(c,evidence(c,false,100,c.evaluatedAt()),50).isEmpty());
        assertTrue(e.borrowEligibleShort(c,evidence(c,true,49,c.evaluatedAt()),50).isEmpty());
        assertTrue(e.borrowEligibleShort(c,evidence(c,true,100,c.evaluatedAt().minusSeconds(301)),50).isEmpty());
        assertTrue(e.borrowEligibleShort(c,evidence(c,true,100,c.evaluatedAt().plusSeconds(1)),50).isEmpty());
        assertTrue(e.borrowEligibleShort(c,evidence(c,true,100,c.evaluatedAt()),0).isEmpty());
        var expired=new BorrowEvidence(1,"RELIANCE-EQ","NSE",c.evaluatedAt().minusSeconds(1),c.evaluatedAt(),100,true,"fixture");
        assertTrue(e.borrowEligibleShort(c,expired,50).isEmpty());
    }

    @Test void smaCrossRequiresFreshCross() {
        var b=fixture(SMA_CROSS);b.add(candle(21,102,104,101,103,1000));
        assertTrue(e.evaluate(SMA_CROSS,LONG,ctx(b)).isEmpty());
    }
    @Test void trendShortRequiresPullbackAndBearishClose() {
        var b=fixture(TREND_SHORT);b.set(19,normal(19,101,1000));
        assertTrue(e.evaluate(TREND_SHORT,SHORT,ctx(b)).isEmpty());
    }
    @Test void breakdownRequiresVolumeAndFreshSupportBreak() {
        var b=fixture(BEARISH_BREAKDOWN);b.set(21,candle(21,100,100,96,97,1499));
        assertTrue(e.evaluate(BEARISH_BREAKDOWN,SHORT,ctx(b)).isEmpty());
        b=fixture(BEARISH_BREAKDOWN);b.set(21,candle(21,100,100,98,99,1500));
        assertTrue(e.evaluate(BEARISH_BREAKDOWN,SHORT,ctx(b)).isEmpty());
    }
    @Test void failedBreakoutRequiresActualRejection() {
        var b=fixture(FAILED_BREAKOUT_SHORT);b.set(10,candle(10,100,105,99,104,1000));
        assertTrue(e.evaluate(FAILED_BREAKOUT_SHORT,SHORT,ctx(b)).isEmpty());
    }
    @Test void vwapRejectionRequiresTouchAndVolume() {
        var b=fixture(VWAP_REJECTION_SHORT);b.set(10,candle(10,99,99,97,98,1000));
        assertTrue(e.evaluate(VWAP_REJECTION_SHORT,SHORT,ctx(b)).isEmpty());
        b=fixture(VWAP_REJECTION_SHORT);b.set(11,candle(11,98,99,95,96,999));
        assertTrue(e.evaluate(VWAP_REJECTION_SHORT,SHORT,ctx(b)).isEmpty());
    }
    @Test void momentumRejectsWeakMove() {
        var b=fixture(BEARISH_MOMENTUM_SHORT);b.set(16,candle(16,101,102,99,100,1000));
        assertTrue(e.evaluate(BEARISH_MOMENTUM_SHORT,SHORT,ctx(b)).isEmpty());
    }
    @Test void overboughtRejectsMoveBelowMean() {
        var b=fixture(OVERBOUGHT_SHORT_REVERSION);b.set(20,candle(20,119,120,107,108,1000));
        assertTrue(e.evaluate(OVERBOUGHT_SHORT_REVERSION,SHORT,ctx(b)).isEmpty());
    }
    @Test void gapRequiresPriorDateAndUnfilledGap() {
        var b=fixture(GAP_DOWN_CONTINUATION);
        assertTrue(e.gapDown(ctx(b),null,null).isEmpty());
        assertTrue(e.gapDown(ctx(b),PRIOR.minusDays(1),prior()).isEmpty());
        b.set(0,candle(0,97,100,96,97,1000));
        assertTrue(e.gapDown(ctx(b),PRIOR,prior()).isEmpty());
    }
    @Test void allOrdinaryRulesRejectDojiWrongDirectionAndStaleData() {
        for(var r:List.of(SMA_CROSS,TREND_SHORT,BEARISH_BREAKDOWN,FAILED_BREAKOUT_SHORT,VWAP_REJECTION_SHORT,BEARISH_MOMENTUM_SHORT,OVERBOUGHT_SHORT_REVERSION)){
            var b=fixture(r);var d=r==SMA_CROSS?LONG:SHORT;int n=b.size();
            assertTrue(e.evaluate(r,d,ctx(b,n+1)).isEmpty());
            assertTrue(e.evaluate(r,d,new ScanContext(1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(n*300L-1),b)).isEmpty());
            assertTrue(e.evaluate(r,d,ctx(b.subList(0,r.minimumCandles()-1))).isEmpty());
            if(r!=SMA_CROSS)assertTrue(e.evaluate(r,LONG,ctx(b)).isEmpty());
            var x=b.getLast();b.set(n-1,candle(n-1,x.close().doubleValue(),x.high().doubleValue(),x.low().doubleValue(),x.close().doubleValue(),x.volume()));
            assertTrue(e.evaluate(r,d,ctx(b)).isEmpty());
        }
    }
    @Test void duplicateGapZeroVolumeAndWrongInstrumentReject() {
        var b=fixture(SMA_CROSS);b.set(1,b.getFirst());assertTrue(e.evaluate(SMA_CROSS,LONG,ctx(b)).isEmpty());
        b=fixture(SMA_CROSS);b.removeFirst();assertTrue(e.evaluate(SMA_CROSS,LONG,ctx(b,21)).isEmpty());
        b=fixture(SMA_CROSS);b.set(0,normal(0,100,0));assertTrue(e.evaluate(SMA_CROSS,LONG,ctx(b)).isEmpty());
        b=fixture(SMA_CROSS);assertTrue(e.evaluate(SMA_CROSS,LONG,new ScanContext(2,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(21*300L),b)).isEmpty());
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayFinalEntryResearch.class));
        assertEquals(9,Rule.values().length);
    }

    private void check(Rule r,Direction d,double price,double stop,double target){
        var c=ctx(fixture(r));var o=e.evaluate(r,d,c).orElseThrow();
        assertEquals(o,e.evaluate(r,d,c).orElseThrow());verify(o,r,d,price,stop,target);
    }
    private static void verify(Observation o,Rule r,Direction d,double price,double stop,double target){
        assertEquals(r,o.rule());assertEquals(d,o.direction());
        assertEquals(0,BigDecimal.valueOf(price).compareTo(o.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(stop).compareTo(o.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(target).compareTo(o.hypotheticalTarget()));
        assertTrue(o.reasons().containsAll(List.of("DIRECTION_EXPLICIT","RESEARCH_ONLY")));
    }
    private static BorrowEvidence evidence(ScanContext c,boolean eligible,long qty,Instant observed){
        return new BorrowEvidence(1,"RELIANCE-EQ","NSE",observed,c.evaluatedAt().plusSeconds(300),qty,eligible,"synthetic fixture");
    }
    private static ArrayList<MarketCandle> fixture(Rule r){
        var b=new ArrayList<MarketCandle>();
        switch(r){
            case SMA_CROSS -> {b=flat(20);b.add(candle(20,100,103,100,102,1000));}
            case TREND_SHORT -> {
                for(int i=0;i<19;i++)b.add(normal(i,120-i,1000));
                b.add(normal(19,107,1000));b.add(candle(20,107,107,99,100,1000));
            }
            case BEARISH_BREAKDOWN,BORROW_ELIGIBLE_SHORT -> {b=flat(21);b.add(candle(21,100,100,96,97,1500));}
            case FAILED_BREAKOUT_SHORT -> {b=flat(10);b.add(candle(10,100,105,99,100,1000));b.add(candle(11,100,101,97,98,1000));}
            case VWAP_REJECTION_SHORT -> {b=flat(10);b.add(candle(10,99,101,97,98,1000));b.add(candle(11,98,99,95,96,1000));}
            case BEARISH_MOMENTUM_SHORT -> {for(int i=0;i<16;i++)b.add(normal(i,i%2==0?100:101,1000));b.add(candle(16,101,102,95,96,1000));}
            case GAP_DOWN_CONTINUATION -> {for(int i=0;i<3;i++)b.add(candle(i,97,98,96,97,1000));b.add(candle(3,97,97,94,95,1000));}
            case OVERBOUGHT_SHORT_REVERSION -> {for(int i=0;i<20;i++)b.add(normal(i,100+i,1000));b.add(candle(20,119,120,114,115,1000));}
        }return b;
    }
    static ArrayList<MarketCandle> flat(int count){var b=new ArrayList<MarketCandle>();for(int i=0;i<count;i++)b.add(normal(i,100,1000));return b;}
    static MarketCandle prior(){var t=PRIOR.atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant();return new MarketCandle(99,1,"NSE","RELIANCE-EQ","2885",null,"ONE_DAY",t,BigDecimal.valueOf(100),BigDecimal.valueOf(105),BigDecimal.valueOf(95),BigDecimal.valueOf(100),10000,"TEST_FIXTURE",t.plusSeconds(86400));}
    static ScanContext ctx(List<MarketCandle>b){return ctx(b,b.size());}
    static ScanContext ctx(List<MarketCandle>b,int n){return new ScanContext(1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(n*300L),b);}
    static MarketCandle normal(int i,double p,long v){return candle(i,p,p+1,p-1,p,v);}
    static MarketCandle candle(int i,double o,double h,double l,double c,long v){var t=OPEN.plusSeconds(i*300L);return new MarketCandle(i+1L,1,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,BigDecimal.valueOf(o),BigDecimal.valueOf(h),BigDecimal.valueOf(l),BigDecimal.valueOf(c),v,"TEST_FIXTURE",t.plusSeconds(300));}

    java.util.List<IntradayAllStrategyReferenceAuditTest.Case> auditCases() {
        var result=new java.util.ArrayList<IntradayAllStrategyReferenceAuditTest.Case>();
        result.add(auditFixture(SMA_CROSS,LONG,102,99,108));
        result.add(auditFixture(TREND_SHORT,SHORT,100,108,84));
        result.add(auditFixture(BEARISH_BREAKDOWN,SHORT,97,101,89));
        result.add(auditFixture(FAILED_BREAKOUT_SHORT,SHORT,98,105,84));
        result.add(auditFixture(VWAP_REJECTION_SHORT,SHORT,96,101,86));
        result.add(auditFixture(BEARISH_MOMENTUM_SHORT,SHORT,96,102,84));
        result.add(auditFixture(OVERBOUGHT_SHORT_REVERSION,SHORT,115,120,105));
        var b=flat(20);b.add(candle(20,100,100,97,98,1000));
        result.add(IntradayAllStrategyReferenceAuditTest.Case.of(SMA_CROSS.strategyId(),IntradayDirectionalResearchScanner.Direction.SHORT,ctx(b),98,101,92));
        return java.util.List.copyOf(result);
    }

    private IntradayAllStrategyReferenceAuditTest.Case auditFixture(Rule r,Direction d,double entry,double stop,double target){
        return IntradayAllStrategyReferenceAuditTest.Case.of(r.strategyId(),IntradayDirectionalResearchScanner.Direction.valueOf(d.name()),ctx(fixture(r)),entry,stop,target);
    }
}
