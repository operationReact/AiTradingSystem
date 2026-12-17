package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayVolatilityBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayVolatilityBreakoutResearchStrategy strategy = new IntradayVolatilityBreakoutResearchStrategy();

    @Test void freshImpulseProducesDeterministicCandidate() {
        var bars=setup();
        var ctx=context(bars,20);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(104).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(98).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(116).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_CLOSE_IMPULSE_ABOVE_1_5_PRIOR_ATR",
                "BULLISH_RANGE_EXPANSION","PRIOR_ATR14_STOP","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void priorAtrExcludesSignalAndFutureBars() {
        var bars=setup();
        assertEquals(2.0,SwingIndicators.atr(bars,18,14),1e-9);
        assertTrue(SwingIndicators.atr(bars,19,14)>2.0);
        bars.add(candle(20,104,150,99,140,1000));
        assertEquals(2.0,SwingIndicators.atr(bars,18,14),1e-9);
    }

    @Test void thresholdEqualityAndWeakImpulseAbstain() {
        var bars=setup();
        for(long price:new long[]{102,103}) {
            bars.set(19,candle(19,100,105,99,price,1000));
            assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
        }
    }

    @Test void bearishBodyAndNarrowRangeGapAbstain() {
        var bars=setup();
        bars.set(19,candle(19,105,106,99,104,1000));
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
        bars.set(19,candle(19,103,105,103,104,1000));
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
    }

    @Test void consecutiveImpulsesDoNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(20,104,111,103,110,1000));
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
    }

    @Test void zeroAtrAndInsufficientWarmupAbstain() {
        var bars=setup();
        for(int i=0;i<19;i++) bars.set(i,candle(i,100,100,100,100,1000));
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
        assertTrue(strategy.evaluate(context(bars.subList(0,19),19)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,21)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(20*300L-1),bars)).isEmpty());
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,101,99,100,0));
        assertTrue(strategy.evaluate(context(bars,20)).isEmpty());
    }

    @Test void wrongVenueIntervalInstrumentAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(20*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) close.add(candle(i,100,101,99,100,1000));
        close.add(candle(74,100,105,99,104,1000));
        assertTrue(strategy.evaluate(context(close,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<19;i++) bars.add(candle(i,100,101,99,100,1000));
        bars.add(candle(19,100,105,99,104,1000));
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
        var bars=setup();
        var ctx=context(bars,20);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-027",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(104),BigDecimal.valueOf(98),BigDecimal.valueOf(116));
    }
}
