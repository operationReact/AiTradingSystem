package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayRangeExpansionBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayRangeExpansionBreakoutResearchStrategy strategy = new IntradayRangeExpansionBreakoutResearchStrategy();

    @Test void rangeExpansionProducesDeterministicCandidate() {
        var ctx=context(setup(),12);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(104).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(99).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(114).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("RANGE_AT_LEAST_2X_PRIOR_10_BAR_MEAN",
                "RANGE_ABOVE_PRIOR_10_BAR_MAX","FRESH_CLOSE_ABOVE_PRIOR_10_BAR_HIGH",
                "BULLISH_BODY_AT_LEAST_HALF_RANGE","CLOSE_IN_UPPER_QUARTILE")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void exactDoubleMeanRangeQualifies() {
        var bars=setup();
        bars.set(11,candle(11,100,103,99,102,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isPresent());
    }

    @Test void insufficientExpansionAbstains() {
        var bars=setup();
        bars.set(11,candle(11,100,103,100,103,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void rangeMustExceedPreviousMaximum() {
        var bars=setup();
        bars.set(2,candle(2,100,101,94,100,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void equalCloseWickOnlyAndWeakBodyAbstain() {
        var bars=setup();
        bars.set(11,candle(11,95,102,94,101,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars.set(11,candle(11,103,105,99,104,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars.set(11,candle(11,99,108,99,104,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void consecutiveBreakoutsDoNotRepeat() {
        var bars=setup();
        bars.add(candle(12,104,113,103,112,1000));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }

    @Test void zeroBaselineRangeAndInsufficientHistoryAbstain() {
        var bars=setup();
        for(int i=0;i<11;i++) bars.set(i,candle(i,100,100,100,100,1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        assertTrue(strategy.evaluate(context(bars.subList(0,11),11)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(12*300L-1),bars)).isEmpty());
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,101,99,100,0));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void wrongVenueIntervalInstrumentAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(12*300L);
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
        for(int i=0;i<11;i++) bars.add(candle(i,100,101,99,100,1000));
        bars.add(candle(11,100,105,99,104,1000));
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
        var ctx=context(setup(),12);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-034",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(104),BigDecimal.valueOf(99),BigDecimal.valueOf(114));
    }
}
