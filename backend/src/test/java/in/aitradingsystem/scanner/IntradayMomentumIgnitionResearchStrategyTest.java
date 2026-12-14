package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMomentumIgnitionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMomentumIgnitionResearchStrategy strategy = new IntradayMomentumIgnitionResearchStrategy();

    @Test void freshIgnitionProducesDeterministicCandidate() {
        var bars = setup();
        var ctx = context(bars,12);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(105).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(99).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(117).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_10_BAR_HIGH_BREAKOUT",
                "VOLUME_AT_LEAST_2X_PRIOR_MEAN","RANGE_AT_LEAST_1_5X_PRIOR_MEAN",
                "STRONG_BULLISH_CANDLE","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void insufficientVolumeRejectsOtherwiseValidSignal() {
        var bars=setup();
        bars.set(11,candle(11,100,106,99,105,1999));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void narrowRangeRejectsOtherwiseValidBreakout() {
        var bars=setup();
        bars.set(11,candle(11,101,103,101,103,2000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void weakBodyAndLongUpperWickRejectSignal() {
        var bars=setup();
        bars.set(11,candle(11,104,106,99,105,2000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars.set(11,candle(11,100,110,99,107,2000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void wickOnlyBreakoutAbstains() {
        var bars=setup();
        bars.set(11,candle(11,100,106,99,101,2000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void consecutiveBreakoutsDoNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(12,105,114,104,113,3000));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatMarketAbstain() {
        assertTrue(strategy.evaluate(context(setup().subList(0,11),11)).isEmpty());
        var bars=setup();
        bars.set(11,candle(11,100,101,99,100,2000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void incompleteStaleAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(12*300L-1),bars)).isEmpty());
        bars.add(candle(12,105,114,104,113,3000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void duplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,101,99,100,0));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void unsupportedVenueIntervalInstrumentAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(12*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) close.add(candle(i,100,101,99,100,1000));
        close.add(candle(74,100,106,99,105,2000));
        assertTrue(strategy.evaluate(context(close,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<11;i++) bars.add(candle(i,100,101,99,100,1000));
        bars.add(candle(11,100,106,99,105,2000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,long open,long high,long low,long close,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,
                "FIVE_MINUTE",t,BigDecimal.valueOf(open),BigDecimal.valueOf(high),BigDecimal.valueOf(low),
                BigDecimal.valueOf(close),volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = setup();
        var ctx = context(bars,12);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-020",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(105),BigDecimal.valueOf(99),BigDecimal.valueOf(117));
    }
}
