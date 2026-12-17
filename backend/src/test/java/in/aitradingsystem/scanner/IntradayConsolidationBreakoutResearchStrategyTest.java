package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayConsolidationBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayConsolidationBreakoutResearchStrategy strategy = new IntradayConsolidationBreakoutResearchStrategy();

    @Test void contractedRangeBreakoutProducesDeterministicCandidate() {
        var ctx=context(setup(),21);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("102").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("99.5").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("107").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("TEN_BAR_RANGE_AT_MOST_1_PERCENT",
                "RANGE_CONTRACTION_AT_MOST_65_PERCENT","FRESH_CONSOLIDATION_BREAKOUT",
                "VOLUME_AT_LEAST_1_5X_CONSOLIDATION_MEAN","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void narrowRangeWithoutContractionAbstains() {
        var bars=setup();
        for(int i=0;i<10;i++) bars.set(i,narrow(i));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void wideConsolidationRejectsEvenWithContraction() {
        var bars=setup();
        bars.set(14,candle(14,"100","101","99","100",1000));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void insufficientVolumeRejectsOtherwiseValidBreakout() {
        var bars=setup();
        bars.set(20,candle(20,"100.5","103","100","102",1499));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void wickOnlyAndBearishBreakoutsAbstain() {
        var bars=setup();
        bars.set(20,candle(20,"100","103","100","100.5",1500));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
        bars.set(20,candle(20,"103","104","100","102",1500));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void breakoutUndercuttingRangeIsRejected() {
        var bars=setup();
        bars.set(20,candle(20,"100","103","99.5","102",1500));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void consecutiveBreakoutsDoNotRepeat() {
        var bars=setup();
        bars.add(candle(21,"102","105","101","104",2000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void insufficientWarmupAndStaleOrIncompleteSignalAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,20),20)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(21*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
        bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,"100","102","98","100",0));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void wrongInstrumentVenueIntervalAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(21*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<64;i++) close.add(candle(i,"100","102","98","100",1000));
        for(int i=64;i<74;i++) close.add(narrow(i));
        close.add(candle(74,"100.5","103","100","102",1500));
        assertTrue(strategy.evaluate(context(close,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<10;i++) bars.add(candle(i,"100","102","98","100",1000));
        for(int i=10;i<20;i++) bars.add(narrow(i));
        bars.add(candle(20,"100.5","103","100","102",1500));
        return bars;
    }

    private static MarketCandle narrow(int i) {
        return candle(i,"100","100.5","99.5","100",1000);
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
        var ctx=context(setup(),21);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-028",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("102"),new BigDecimal("99.5"),new BigDecimal("107"));
    }
}
