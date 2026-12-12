package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearch.Direction.*;
import in.aitradingsystem.scanner.IntradayFinalRiskResearch.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayFinalRiskResearchTest {
    private final IntradayFinalRiskResearch e=new IntradayFinalRiskResearch();

    @Test void volatilityTargetCapsExposureAtOne() {
        var c=ctx(variable());
        var r=e.volatilityTarget(c,0.005).orElseThrow();
        assertEquals(Rule.VOLATILITY_TARGETING,r.rule());
        assertTrue(r.realizedFiveMinuteVolatility()>0.005);
        assertEquals(0.005/r.realizedFiveMinuteVolatility(),r.exposureFraction(),1e-12);
        assertEquals(1.0,e.volatilityTarget(c,0.05).orElseThrow().exposureFraction(),1e-12);
    }
    @Test void volatilityTargetRejectsInvalidAndDegenerateSamples() {
        assertTrue(e.volatilityTarget(ctx(flat(21)),0.005).isEmpty());
        assertTrue(e.volatilityTarget(ctx(variable()),Double.NaN).isEmpty());
        assertTrue(e.volatilityTarget(ctx(variable()),0).isEmpty());
        assertTrue(e.volatilityTarget(ctx(variable()),0.11).isEmpty());
    }
    @Test void rangeForecastUsesTwentyCompletedTrueRanges() {
        var r=e.rangeForecast(ctx(flat(21))).orElseThrow();
        assertEquals(Rule.RANGE_FORECAST,r.rule());
        eq("2",r.expectedNextBarTrueRange());eq("2",r.observedSessionRange());
        assertEquals(OPEN.plusSeconds(21*300L),r.asOf());
        var b=flat(21);b.set(20,candle(20,105,106,104,105,1000));
        eq("2.2",e.rangeForecast(ctx(b)).orElseThrow().expectedNextBarTrueRange());
    }
    @Test void timeExitUsesEarlierHoldingDeadlineOrSessionCutoff() {
        var t=OPEN.plusSeconds(60*60);
        var hold=e.timeExit(t,t.plusSeconds(1799),Duration.ofMinutes(30)).orElseThrow();
        assertFalse(hold.exitDue());assertEquals(t.plusSeconds(1800),hold.deadline());
        assertTrue(e.timeExit(t,t.plusSeconds(1800),Duration.ofMinutes(30)).orElseThrow().exitDue());
        var late=OPEN.plusSeconds(5*3600+45*60);
        var cutoff=OPEN.plusSeconds(6*3600);
        var r=e.timeExit(late,cutoff,Duration.ofHours(1)).orElseThrow();
        assertTrue(r.exitDue());assertEquals(cutoff,r.deadline());
    }
    @Test void timeExitRejectsInvalidHoldingAndTimeOrdering() {
        assertTrue(e.timeExit(OPEN,OPEN.minusSeconds(1),Duration.ofMinutes(1)).isEmpty());
        assertTrue(e.timeExit(OPEN,OPEN,Duration.ZERO).isEmpty());
        assertTrue(e.timeExit(OPEN.minusSeconds(1),OPEN,Duration.ofMinutes(1)).isEmpty());
        assertTrue(e.timeExit(OPEN,OPEN,Duration.ofHours(7)).isEmpty());
    }
    @Test void correlationRejectsSameSideAndAllowsHedgeWithinThreshold() {
        var c=ctx(variable());var other=other(c,2);
        var same=e.correlation(c,LONG,List.of(new Holding(other,LONG)),0.8).orElseThrow();
        assertFalse(same.withinLimit());assertEquals(1,same.maxAlignedCorrelation(),1e-10);
        var hedge=e.correlation(c,LONG,List.of(new Holding(other,SHORT)),0.8).orElseThrow();
        assertTrue(hedge.withinLimit());assertEquals(0,hedge.maxAlignedCorrelation(),1e-10);
        assertTrue(e.correlation(c,LONG,List.of(),0.8).orElseThrow().withinLimit());
    }
    @Test void correlationRequiresCompleteSynchronizedDistinctHoldings() {
        var c=ctx(variable());var other=other(c,2);
        assertTrue(e.correlation(c,LONG,null,0.8).isEmpty());
        assertTrue(e.correlation(c,LONG,List.of(new Holding(other,LONG),new Holding(other,SHORT)),0.8).isEmpty());
        assertTrue(e.correlation(c,LONG,List.of(new Holding(ctx(flat(21)),LONG)),0.8).isEmpty());
        var stale=new ScanContext(other.instrumentId(),other.tradingSymbol(),other.exchange(),other.interval(),other.evaluatedAt().plusSeconds(1),other.candles());
        assertTrue(e.correlation(c,LONG,List.of(new Holding(stale,LONG)),0.8).isEmpty());
        assertTrue(e.correlation(c,LONG,List.of(),1.1).isEmpty());
    }
    @Test void volatilitySizingConstrainedByRiskAndNotional() {
        var c=ctx(flat(16));
        var r=e.volatilitySizing(c,bd("100"),bd("2000")).orElseThrow();
        assertEquals(Rule.VOLATILITY_SIZING,r.rule());assertEquals(20,r.hypotheticalQuantity());eq("4",r.riskPerShare());eq("2000",r.notional());
        assertEquals(10,e.volatilitySizing(c,bd("40"),bd("10000")).orElseThrow().hypotheticalQuantity());
        assertEquals(0,e.volatilitySizing(c,bd("1"),bd("10000")).orElseThrow().hypotheticalQuantity());
        assertTrue(e.volatilitySizing(c,bd("0"),bd("10000")).isEmpty());
    }
    @Test void gapFilterAcceptsBoundaryAndRejectsLargerGap() {
        var b=flat(1);b.set(0,normal(0,97,1000));
        var c=ctx(b);
        var r=e.gapRisk(c,PRIOR,prior(),bd("0.03")).orElseThrow();
        eq("0.03",r.absoluteGapFraction());assertTrue(r.withinLimit());
        assertFalse(e.gapRisk(c,PRIOR,prior(),bd("0.029")).orElseThrow().withinLimit());
        assertTrue(e.gapRisk(c,PRIOR.minusDays(1),prior(),bd("0.03")).isEmpty());
        assertTrue(e.gapRisk(c,PRIOR,null,bd("0.03")).isEmpty());
    }
    @Test void liquidityChecksFreshSpreadSizeAndObservedNotional() {
        var c=ctx(flat(20));var q=quote(c,100,200);
        var r=e.liquidity(c,LONG,q,150,bd("0.003"),bd("100000")).orElseThrow();
        assertEquals(Rule.LIQUIDITY_CHECK,r.rule());assertTrue(r.withinLimit());eq("0.002",r.spreadFraction());eq("100000",r.meanBarNotional());
        assertFalse(e.liquidity(c,SHORT,q,150,bd("0.003"),bd("100000")).orElseThrow().withinLimit());
        assertFalse(e.liquidity(c,LONG,q,150,bd("0.001"),bd("100000")).orElseThrow().withinLimit());
        assertFalse(e.liquidity(c,LONG,q,150,bd("0.003"),bd("100001")).orElseThrow().withinLimit());
    }
    @Test void liquidityRejectsStaleCrossedOrFutureQuotes() {
        var c=ctx(flat(20));
        for(var q:List.of(new Quote(1,"RELIANCE-EQ","NSE",c.evaluatedAt().minusSeconds(6),bd("99.9"),bd("100.1"),100,100),
                new Quote(1,"RELIANCE-EQ","NSE",c.evaluatedAt().plusSeconds(1),bd("99.9"),bd("100.1"),100,100),
                new Quote(1,"RELIANCE-EQ","NSE",c.evaluatedAt(),bd("101"),bd("100"),100,100)))
            assertTrue(e.liquidity(c,LONG,q,50,bd("0.003"),bd("1000")).isEmpty());
        assertTrue(e.liquidity(c,LONG,null,50,bd("0.003"),bd("1000")).isEmpty());
    }
    @Test void participationUsesConservativeMeanAndReservations() {
        var b=flat(20);
        for(int i=15;i<20;i++)b.set(i,normal(i,100,500));
        var r=e.participation(ctx(b),bd("0.1"),20).orElseThrow();
        assertEquals(50,r.capPerBar());assertEquals(30,r.remainingQuantity());
        assertEquals(0,e.participation(ctx(b),bd("0.1"),80).orElseThrow().remainingQuantity());
        assertTrue(e.participation(ctx(b),bd("0.11"),0).isEmpty());
        assertTrue(e.participation(ctx(b),bd("0.1"),-1).isEmpty());
    }
    @Test void orderSlicesPreserveQuantityAndCapWithoutExecution() {
        var r=e.slice(101,40,3).orElseThrow();
        assertEquals(Rule.SLICING_RESEARCH,r.rule());assertEquals(List.of(34L,34L,33L),r.hypotheticalSlices());assertEquals(101,r.totalQuantity());
        assertEquals(List.of(5L),e.slice(5,10,1).orElseThrow().hypotheticalSlices());
        assertTrue(e.slice(101,40,2).isEmpty());assertTrue(e.slice(0,40,3).isEmpty());
        assertTrue(e.slice(Long.MAX_VALUE,1,100).isEmpty());
    }
    @Test void incompleteStaleAndDuplicateBarsAreRejected() {
        var b=variable();var stale=ctx(b,22);
        assertTrue(e.volatilityTarget(stale,0.005).isEmpty());assertTrue(e.rangeForecast(stale).isEmpty());
        assertTrue(e.volatilitySizing(stale,bd("100"),bd("2000")).isEmpty());
        assertTrue(e.participation(stale,bd("0.1"),0).isEmpty());
        b.set(1,b.getFirst());var duplicate=ctx(b);
        assertTrue(e.rangeForecast(duplicate).isEmpty());
        assertTrue(e.correlation(duplicate,LONG,List.of(),0.8).isEmpty());
    }
    @Test void allEighteenRulesHaveDistinctCatalogueIds() {
        var ids=new java.util.HashSet<String>();
        for(var r:IntradayFinalEntryResearch.Rule.values())assertTrue(ids.add(r.strategyId()));
        for(var r:Rule.values())assertTrue(ids.add(r.strategyId()));
        assertEquals(18,ids.size());assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayFinalRiskResearch.class));
    }

    private static ArrayList<MarketCandle> variable(){var b=new ArrayList<MarketCandle>();for(int i=0;i<21;i++)b.add(normal(i,i%2==0?100:101,1000));return b;}
    private static ScanContext other(ScanContext c,long id){
        var b=new ArrayList<MarketCandle>();
        for(var x:c.candles())b.add(new MarketCandle(x.id(),id,x.exchange(),"OTHER-EQ","999",x.catalogueVersion(),x.interval(),x.candleTime(),x.open(),x.high(),x.low(),x.close(),x.volume(),x.source(),x.fetchedAt()));
        return new ScanContext(id,"OTHER-EQ",c.exchange(),c.interval(),c.evaluatedAt(),b);
    }
    private static Quote quote(ScanContext c,long bid,long ask){return new Quote(1,"RELIANCE-EQ","NSE",c.evaluatedAt(),bd("99.9"),bd("100.1"),bid,ask);}
    private static BigDecimal bd(String v){return new BigDecimal(v);}
    private static void eq(String expected,BigDecimal actual){assertEquals(0,bd(expected).compareTo(actual));}
}
