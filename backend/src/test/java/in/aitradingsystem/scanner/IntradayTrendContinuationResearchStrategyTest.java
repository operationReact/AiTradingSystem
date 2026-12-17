package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayTrendContinuationResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayTrendContinuationResearchStrategy strategy = new IntradayTrendContinuationResearchStrategy();

    @Test void freshContinuationProducesDeterministicCandidate() {
        var bars=setup();
        var ctx=context(bars,26);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("122").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("119.5").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("127").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("RISING_20_BAR_SMA",
                "FIVE_BAR_CONSOLIDATION_ABOVE_SMA","CONSOLIDATION_RANGE_AT_MOST_1_5_PERCENT",
                "FRESH_CONSOLIDATION_BREAKOUT","PRIOR_VOLUME_CONFIRMED","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void fallingTrendRejectsBreakout() {
        var bars=setup();
        for(int i=0;i<20;i++) bars.set(i,normal(i,145-i));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void broadConsolidationRejectsBreakout() {
        var bars=setup();
        bars.set(22,normal(22,117));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void flatTrendRejectsBreakout() {
        var bars=setup();
        for(int i=0;i<25;i++) bars.set(i,normal(i,120));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void wickOnlyBreakoutAndWeakVolumeAbstain() {
        var bars=setup();
        bars.set(25,candle(25,"120","123","120","120.5",1000));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
        bars.set(25,candle(25,"120","123","120","122",999));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void invalidatedConsolidationAbstains() {
        var bars=setup();
        bars.set(25,candle(25,"120","123","119","122",1000));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void ongoingBreakoutDoesNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(26,"122","125","121","124",1000));
        assertTrue(strategy.evaluate(context(bars,27)).isEmpty());
    }

    @Test void insufficientHistoryStaleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,25),25)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,27)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(26*300L-1),bars)).isEmpty());
        bars.add(normal(26,123));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,27)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,"100","100.5","99.5","100",0));
        assertTrue(strategy.evaluate(context(bars,26)).isEmpty());
    }

    @Test void wrongVenueIntervalInstrumentAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(26*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) close.add(normal(i,120));
        close.add(candle(74,"120","123","120","122",1000));
        assertTrue(strategy.evaluate(context(close,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<20;i++) bars.add(normal(i,100+i));
        for(int i=20;i<25;i++) bars.add(normal(i,120));
        bars.add(candle(25,"120","123","120","122",1000));
        return bars;
    }

    private static MarketCandle normal(int i,long price) {
        var p=BigDecimal.valueOf(price);
        return candle(i,p.toPlainString(),p.add(new BigDecimal("0.5")).toPlainString(),
                p.subtract(new BigDecimal("0.5")).toPlainString(),p.toPlainString(),1000);
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,String open,String high,String low,String close,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,
                new BigDecimal(open),new BigDecimal(high),new BigDecimal(low),new BigDecimal(close),
                volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars=setup();
        var ctx=context(bars,26);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-021",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("122"),new BigDecimal("119.5"),new BigDecimal("127"));
    }
}
