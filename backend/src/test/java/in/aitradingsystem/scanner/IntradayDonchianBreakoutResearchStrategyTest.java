package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayDonchianBreakoutResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayDonchianBreakoutResearchStrategy strategy = new IntradayDonchianBreakoutResearchStrategy();

    @Test void freshBreakoutProducesDeterministicCandidateAtVolumeBoundary() {
        var ctx=context(setup(),22);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(104).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(101).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(110).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_CLOSE_ABOVE_PRIOR_20_BAR_HIGH",
                "VOLUME_AT_LEAST_1_5X_PRIOR_20_BAR_MEAN","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void insufficientVolumeRejectsBreakout() {
        var bars=setup();
        bars.set(21,candle(21,104,105,102,104,1499));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void wickOnlyBreakoutAndEqualCloseAbstain() {
        var bars=setup();
        bars.set(21,candle(21,100,105,99,100,2000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars.set(21,candle(21,100,105,99,101,2000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void priorChannelIncludesOldestOfTwentyBars() {
        var bars=setup();
        bars.set(1,candle(1,100,110,99,100,1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void consecutiveChannelBreakoutsDoNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(22,104,108,103,107,3000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatPricesAbstain() {
        assertTrue(strategy.evaluate(context(setup().subList(0,21),21)).isEmpty());
        var bars=setup();
        bars.set(21,normal(21));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void staleAndIncompleteLatestBarAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(22*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,100,101,99,100,0));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void wrongInstrumentVenueAndIntervalAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(22*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    @Test void marketCloseAbstains() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) bars.add(normal(i));
        bars.add(candle(74,104,105,102,104,1500));
        assertTrue(strategy.evaluate(context(bars,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<21;i++) bars.add(normal(i));
        bars.add(candle(21,104,105,102,104,1500));
        return bars;
    }

    private static MarketCandle normal(int i) {
        return candle(i,100,101,99,100,1000);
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
        var ctx=context(setup(),22);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-025",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(104),BigDecimal.valueOf(101),BigDecimal.valueOf(110));
    }
}
