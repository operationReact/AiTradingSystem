package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayCupHandleResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayCupHandleResearchStrategy strategy = new IntradayCupHandleResearchStrategy();

    @Test void roundedCupAndHandleProducesDeterministicCandidate() {
        var ctx=context(setup(),18);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(112).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(106).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(124).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("ROUNDED_13_BAR_CUP",
                "RIMS_WITHIN_1_PERCENT","HANDLE_RETRACE_10_TO_50_PERCENT",
                "HANDLE_VOLUME_CONTRACTION","FRESH_CLOSE_ABOVE_CUP_RIMS",
                "VOLUME_AT_LEAST_1_5X_HANDLE_MEAN","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void asymmetricRimsAbstain() {
        var bars=setup();
        bars.set(12,normal(12,107,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void sharpOrIrregularBottomAbstains() {
        var bars=setup();
        bars.set(6,normal(6,104,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void excessiveCupDepthAndBrokenArmAbstain() {
        var bars=setup();
        bars.set(6,normal(6,85,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(3,normal(3,106,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void deepHandleAndRimBreachAbstain() {
        var bars=setup();
        bars.set(15,normal(15,103,500));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(15,normal(15,110,500));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void absentHandleVolumeContractionAndWeakBreakoutAbstain() {
        var bars=setup();
        for(int i=13;i<17;i++) bars.set(i,normal(i,bars.get(i).close().longValueExact(),1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(17,candle(17,109,113,108,112,749));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void wickOnlyBearishBodyAndHandleUndercutAbstain() {
        var bars=setup();
        bars.set(17,candle(17,109,113,108,111,750));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars.set(17,candle(17,113,114,108,112,750));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars.set(17,candle(17,109,113,106,112,750));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void consecutiveBreakoutDoesNotRepeat() {
        var bars=setup();
        bars.add(candle(18,112,115,111,114,1000));
        assertTrue(strategy.evaluate(context(bars,19)).isEmpty());
    }

    @Test void missingWarmupStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,17),17)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,19)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(18*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesZeroVolumeAndWrongInstrumentAbstain() {
        var bars=setup();
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(0,normal(0,110,0));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(18*300L),setup())).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        long[] cup={110,108,105,102,100,99,99,99,100,102,105,108,110};
        for(int i=0;i<cup.length;i++) bars.add(normal(i,cup[i],1000));
        long[] handle={109,108,107,108};
        for(int i=0;i<handle.length;i++) bars.add(normal(i+13,handle[i],500));
        bars.add(candle(17,109,113,108,112,750));
        return bars;
    }

    private static MarketCandle normal(int i,long price,long volume) {
        return candle(i,price,price+1,price-1,price,volume);
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,long open,long high,long low,long close,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,
                BigDecimal.valueOf(open),BigDecimal.valueOf(high),BigDecimal.valueOf(low),
                BigDecimal.valueOf(close),volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var ctx=context(setup(),18);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-032",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(112),BigDecimal.valueOf(106),BigDecimal.valueOf(124));
    }
}
