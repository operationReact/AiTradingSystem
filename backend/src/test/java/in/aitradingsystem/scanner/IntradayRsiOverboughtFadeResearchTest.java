package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayRsiOverboughtFadeResearchTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayRsiOverboughtFadeResearch strategy = new IntradayRsiOverboughtFadeResearch();

    @Test void freshBearishCrossProducesTypedObservation() {
        var ctx=context(setup(),30);
        var o=strategy.evaluate(ctx).orElseThrow();
        assertEquals(o,strategy.evaluate(ctx).orElseThrow());
        assertEquals(IntradayRsiOverboughtFadeResearch.NAME,o.strategy());
        assertEquals(100.0,o.previousRsi(),1e-9);
        assertEquals(65.0,o.currentRsi(),1e-9);
        assertEquals(0,BigDecimal.valueOf(121).compareTo(o.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(129).compareTo(o.invalidationAbove()));
        assertEquals(0,BigDecimal.valueOf(105).compareTo(o.hypotheticalTargetBelow()));
        assertTrue(o.reasons().containsAll(List.of("FRESH_RSI14_CROSS_BELOW_70",
                "RSI14_AT_LEAST_50","BEARISH_CLOSE","BEARISH_RESEARCH_ONLY")));
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayRsiOverboughtFadeResearch.class));
    }

    @Test void remainsOverboughtAndMonotonicRiseAbstain() {
        var bars=setup();
        bars.set(29,candle(29,128,129,125,126,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
        bars.set(29,normal(29,129,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
    }

    @Test void excessiveRsiDropAbstains() {
        var bars=setup();
        bars.set(29,candle(29,128,129,109,110,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
    }

    @Test void bullishOrDojiBodyRejectsBearishRsiCross() {
        var bars=setup();
        bars.set(29,candle(29,120,122,119,121,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
        bars.set(29,normal(29,121,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
    }

    @Test void sustainedBelowThresholdDoesNotRepeat() {
        var bars=setup();
        bars.add(candle(30,121,122,119,120,1000));
        assertTrue(strategy.evaluate(context(bars,31)).isEmpty());
    }

    @Test void flatOrMonotonicFallingPricesAbstain() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<30;i++) bars.add(normal(i,100,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
        for(int i=0;i<30;i++) bars.set(i,normal(i,100-i,1000));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
    }

    @Test void insufficientWarmupStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars.subList(0,29),29)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,31)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(30*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
        bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
        bars=setup();
        bars.set(0,normal(0,100,0));
        assertTrue(strategy.evaluate(context(bars,30)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(30*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    @Test void marketCloseAbstains() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) bars.add(normal(i,100+i,1000));
        bars.add(candle(74,173,174,165,166,1000));
        assertTrue(strategy.evaluate(context(bars,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<29;i++) bars.add(normal(i,100+i,1000));
        bars.add(candle(29,128,129,120,121,1000));
        return bars;
    }

    private static MarketCandle normal(int i,long p,long volume) {
        return candle(i,p,p+1,p-1,p,volume);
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
        var ctx=context(setup(),30);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-037",IntradayDirectionalResearchScanner.Direction.SHORT,ctx,BigDecimal.valueOf(121),BigDecimal.valueOf(129),BigDecimal.valueOf(105));
    }
}
