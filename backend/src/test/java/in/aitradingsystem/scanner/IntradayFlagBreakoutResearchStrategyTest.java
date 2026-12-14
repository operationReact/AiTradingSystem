package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayFlagBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayFlagBreakoutResearchStrategy strategy = new IntradayFlagBreakoutResearchStrategy();

    @Test void confirmedFlagProducesDeterministicCandidate() {
        var ctx=context(setup(),11);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(111).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(105).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(123).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FIVE_BAR_POLE_GAIN_AT_LEAST_2_PERCENT",
                "FOUR_BAR_DESCENDING_FLAG","FLAG_RETRACE_10_TO_50_PERCENT","FLAG_VOLUME_CONTRACTION",
                "FRESH_CLOSE_ABOVE_FLAG_HIGH","VOLUME_AT_LEAST_1_5X_FLAG_MEAN")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void nonMonotonicPoleAbstains() {
        var bars=setup();
        bars.set(3,candle(3,103,104,102,103,1000));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void nonDescendingFlagAbstains() {
        var bars=setup();
        bars.set(7,candle(7,109,111,108,110,500));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void deepRetracementAbstains() {
        var bars=setup();
        bars.set(9,candle(9,107,107,104,106,500));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void noVolumeContractionAndWeakBreakoutVolumeAbstain() {
        var bars=setup();
        for(int i=6;i<=9;i++) bars.set(i,normal(i,115-i,1000));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
        bars=setup();
        bars.set(10,candle(10,107,112,106,111,749));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void wickOnlyEqualCloseAndFloorUndercutAbstain() {
        var bars=setup();
        bars.set(10,candle(10,107,112,106,110,750));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
        bars.set(10,candle(10,107,112,105,111,750));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void repeatedBreakoutAbstains() {
        var bars=setup();
        bars.add(candle(11,111,115,110,114,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,10),10)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(11*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
        bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
        bars=setup();
        bars.set(0,normal(0,100,0));
        assertTrue(strategy.evaluate(context(bars,11)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(11*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<=5;i++) bars.add(normal(i,100+2*i,1000));
        for(int i=6;i<=9;i++) bars.add(normal(i,115-i,500));
        bars.add(candle(10,107,112,106,111,750));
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
        var ctx=context(setup(),11);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-030",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(111),BigDecimal.valueOf(105),BigDecimal.valueOf(123));
    }
}
