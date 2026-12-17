package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayTsiMomentumResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayTsiMomentumResearchStrategy strategy = new IntradayTsiMomentumResearchStrategy();

    @Test void freshPositiveTsiCrossProducesDeterministicCandidate() {
        var bars = setup();
        var ctx = context(bars, 50);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(103).compareTo(candidate.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(99).compareTo(candidate.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(111).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_TSI_CROSS_ABOVE_SIGNAL",
                "POSITIVE_RISING_TSI", "RISING_CLOSE", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void knownTsiAndSignalValuesDoNotReadFutureBars() {
        var bars = setup();
        var previous = IntradayTsiMomentumResearchStrategy.tsi(bars,48);
        var current = IntradayTsiMomentumResearchStrategy.tsi(bars,49);
        assertEquals(-0.3076923076923077, previous.value(), 1e-9);
        assertEquals(-0.04395604395604396, previous.signal(), 1e-9);
        assertEquals(2.4516129032258065, current.value(), 1e-9);
        assertEquals(0.5799361928394187, current.signal(), 1e-9);
        bars.add(candle(50,200,1000));
        assertEquals(current, IntradayTsiMomentumResearchStrategy.tsi(bars,49));
    }

    @Test void monotonicAndFlatPricesHaveKnownOscillatorLimits() {
        for (int direction : new int[]{-1,0,1}) {
            var bars = new ArrayList<MarketCandle>();
            for (int i=0;i<50;i++) bars.add(candle(i,100+direction*i,1000));
            var tsi=IntradayTsiMomentumResearchStrategy.tsi(bars,49);
            assertEquals(100.0*direction,tsi.value(),1e-9);
            assertEquals(100.0*direction,tsi.signal(),1e-9);
            assertTrue(strategy.evaluate(context(bars,50)).isEmpty());
        }
    }

    @Test void bearishMoveAndInsufficientHistoryAbstain() {
        var bars=setup();
        bars.set(49,candle(49,98,1000));
        assertTrue(strategy.evaluate(context(bars,50)).isEmpty());
        assertTrue(strategy.evaluate(context(bars.subList(0,49),49)).isEmpty());
    }

    @Test void sustainedMomentumDoesNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(50,104,1000));
        assertTrue(strategy.evaluate(context(bars,51)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,51)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(50*300L-1),bars)).isEmpty());
        bars.add(candle(50,104,1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,51)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,50)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,0));
        assertTrue(strategy.evaluate(context(bars,50)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(50*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    @Test void marketCloseAbstains() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) bars.add(candle(i,100+i%2,1000));
        bars.add(candle(74,103,1000));
        assertTrue(strategy.evaluate(context(bars,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<49;i++) bars.add(candle(i,100+i%2,1000));
        bars.add(candle(49,103,1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,long price,long volume) {
        var p=BigDecimal.valueOf(price);
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,
                p,p.add(BigDecimal.ONE),p.subtract(BigDecimal.ONE),p,volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = setup();
        var ctx = context(bars, 50);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-022",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(103),BigDecimal.valueOf(99),BigDecimal.valueOf(111));
    }
}
