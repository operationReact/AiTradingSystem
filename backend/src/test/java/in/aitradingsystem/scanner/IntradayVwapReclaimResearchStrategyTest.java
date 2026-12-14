package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayVwapReclaimResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayVwapReclaimResearchStrategy strategy = new IntradayVwapReclaimResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var ctx=context(setup(),12);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("100").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("97").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("105").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("THREE_CLOSES_BELOW_SESSION_VWAP", "BULLISH_VWAP_RECLAIM_WITHIN_0_5_PERCENT", "PRIOR_VOLUME_CONFIRMED", "PRIOR_SESSION_HIGH_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void vwapUsesOnlyCompletedPrefix() {
        var bars=setup();
        var v=IntradayVwapReclaimResearchStrategy.anchoredVwap(bars,11);
        assertEquals(99.611111111111,v.doubleValue(),1e-9);
        bars.add(normal(12,"200",1000));
        assertEquals(v,IntradayVwapReclaimResearchStrategy.anchoredVwap(bars,11));
    }
    @Test void requiresThreeBelowVwapCloses() {
        var bars=setup(); bars.set(9,normal(9,"101",1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }
    @Test void extendedOrNonReclaimingPriceAbstains() {
        var bars=setup(); bars.set(11,candle(11,"99","104","99","103",1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars.set(11,candle(11,"98","99","97","98.5",1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }
    @Test void lowVolumeOrNoIntrabarVwapTouchAbstains() {
        var bars=setup(); bars.set(11,candle(11,"99","101","99","100",999));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars.set(11,candle(11,"99.9","101","99.9","100",1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }
    @Test void insufficientRewardToPriorHighAbstains() {
        var bars=setup(); bars.set(0,normal(0,"100",1000));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }
    @Test void nextBarDoesNotRepeatReclaim() {
        var bars=setup(); bars.add(candle(12,"100","101","99","100.5",1000));
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
    }
    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        int minimum=strategy.minimumCandles();
        assertTrue(strategy.evaluate(context(bars.subList(0,minimum-1),minimum-1)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,13)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(12*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars=setup(); bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(strategy.evaluate(context(bars,12)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(12*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<8;i++) bars.add(normal(i,"100",1000));
        bars.set(0,candle(0,"100","105","99","100",1000));
        for(int i=8;i<11;i++) bars.add(normal(i,"98",1000));
        bars.add(candle(11,"99","101","99","100",1000));
        return bars;
    }

    private static MarketCandle normal(int i,String price,long volume) {
        var p=new BigDecimal(price);
        return candle(i,price,p.add(BigDecimal.ONE).toPlainString(),
                p.subtract(BigDecimal.ONE).toPlainString(),price,volume);
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,String open,String high,String low,String close,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,
                new BigDecimal(open),new BigDecimal(high),new BigDecimal(low),new BigDecimal(close),
                volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var ctx=context(setup(),12);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-039",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("100"),new BigDecimal("97"),new BigDecimal("105"));
    }
}
