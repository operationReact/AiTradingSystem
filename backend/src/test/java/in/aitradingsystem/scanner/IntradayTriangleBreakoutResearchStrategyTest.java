package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayTriangleBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayTriangleBreakoutResearchStrategy strategy = new IntradayTriangleBreakoutResearchStrategy();

    @Test void convergingTriangleProducesDeterministicCandidate() {
        var ctx=context(setup(),13);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(107).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(94).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(133).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("THREE_BLOCK_DESCENDING_HIGHS",
                "THREE_BLOCK_ASCENDING_LOWS","FINAL_WIDTH_AT_MOST_60_PERCENT",
                "FRESH_CLOSE_ABOVE_TRIANGLE_CEILING","VOLUME_AT_LEAST_1_5X_FINAL_BLOCK_MEAN")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void nonDescendingHighsAbstain() {
        var bars=setup();
        bars.set(5,candle(5,100,110,92,100,1000));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void nonAscendingLowsAbstain() {
        var bars=setup();
        bars.set(5,candle(5,100,108,90,100,1000));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void insufficientConvergenceAbstains() {
        var bars=setup();
        bars.set(8,candle(8,100,107,94,100,1000));
        bars.set(12,candle(12,100,109,96,108,1500));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void equalCloseAndWickOnlyBreakoutAbstain() {
        var bars=setup();
        bars.set(12,candle(12,100,108,96,106,1500));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void weakVolumeBearishBodyAndFloorUndercutAbstain() {
        var bars=setup();
        bars.set(12,candle(12,100,108,96,107,1499));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        bars.set(12,candle(12,108,109,96,107,1500));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        bars.set(12,candle(12,100,108,94,107,1500));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void repeatedBreakoutAbstains() {
        var bars=setup();
        bars.add(candle(13,107,111,96,110,2000));
        assertTrue(strategy.evaluate(context(bars,14)).isEmpty());
    }

    @Test void missingWarmupStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,12),12)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,14)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(13*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,110,90,100,0));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(13*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<12;i++) {
            int step=(i/4)*2;
            bars.add(candle(i,100,110-step,90+step,100,1000));
        }
        bars.add(candle(12,100,108,96,107,1500));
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
        var ctx=context(setup(),13);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-031",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(107),BigDecimal.valueOf(94),BigDecimal.valueOf(133));
    }
}
