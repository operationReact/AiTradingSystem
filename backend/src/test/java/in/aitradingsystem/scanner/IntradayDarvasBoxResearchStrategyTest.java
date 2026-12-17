package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayDarvasBoxResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayDarvasBoxResearchStrategy strategy = new IntradayDarvasBoxResearchStrategy();

    @Test void confirmedBoxBreakoutProducesDeterministicCandidate() {
        var ctx=context(setup(),18);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(111).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(100).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(133).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("DARVAS_CONFIRMED_BOX_TOP",
                "DARVAS_CONFIRMED_BOX_FLOOR","FRESH_CLOSE_ABOVE_BOX",
                "VOLUME_AT_LEAST_1_5X_PRIOR_MEAN","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void equalHighDuringTopConfirmationAbstains() {
        var bars=setup();
        bars.set(11,candle(11,105,110,103,106,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void newHighBeforeBreakoutInvalidatesOldBox() {
        var bars=setup();
        bars.set(16,candle(16,106,111,103,108,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void floorNeedsThreeCompletedConfirmationBarsBeforeSignal() {
        var bars=setup();
        bars.set(15,candle(15,104,108,98,106,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void tiedFloorAndSignalUndercutAbstain() {
        var bars=setup();
        bars.set(14,candle(14,102,106,100,104,1000));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(17,candle(17,108,112,99,111,1500));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void wickOnlyEqualCloseBearishBodyAndLowVolumeAbstain() {
        var bars=setup();
        bars.set(17,candle(17,108,112,107,110,1500));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars.set(17,candle(17,112,113,108,111,1500));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars.set(17,candle(17,108,112,107,111,1499));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void repeatedBreakoutAbstains() {
        var bars=setup();
        bars.add(candle(18,111,114,110,113,2000));
        assertTrue(strategy.evaluate(context(bars,19)).isEmpty());
    }

    @Test void missingWarmupStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,17),17)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,19)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(18*300L-1),bars)).isEmpty());
    }

    @Test void gapDuplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,101,99,100,0));
        assertTrue(strategy.evaluate(context(bars,18)).isEmpty());
    }

    @Test void wrongVenueIntervalOrInstrumentAbstains() {
        var bars=setup();
        var at=OPEN.plusSeconds(18*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<10;i++) bars.add(candle(i,100,101,99,100,1000));
        bars.add(candle(10,105,110,104,108,1000));
        bars.add(candle(11,107,109,103,106,1000));
        bars.add(candle(12,105,108,102,104,1000));
        bars.add(candle(13,104,107,100,102,1000));
        bars.add(candle(14,102,106,101,104,1000));
        bars.add(candle(15,104,108,102,106,1000));
        bars.add(candle(16,106,109,103,108,1000));
        bars.add(candle(17,108,112,107,111,1500));
        return bars;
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
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-029",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(111),BigDecimal.valueOf(100),BigDecimal.valueOf(133));
    }
}
