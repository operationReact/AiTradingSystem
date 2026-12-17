package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayKeltnerReversionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayKeltnerReversionResearchStrategy strategy = new IntradayKeltnerReversionResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var ctx=context(setup(),22);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("97").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("95").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("99.28").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_RECOVERY_ABOVE_LOWER_KELTNER_CHANNEL", "EMA20_MINUS_2_ATR10", "BULLISH_RECOVERY_BELOW_EMA", "EMA_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void channelUsesEmaAndWilderAtrWithoutFutureBars() {
        var bars=setup();
        assertEquals(99.52380952380952,SwingIndicators.ema(bars,20,20),1e-9);
        assertEquals(1.4,SwingIndicators.atr(bars,20,10),1e-9);
        assertEquals(99.28344671201813,SwingIndicators.ema(bars,21,20),1e-9);
        assertEquals(1.51,SwingIndicators.atr(bars,21,10),1e-9);
        bars.add(normal(22,"120",1000));
        assertEquals(1.51,SwingIndicators.atr(bars,21,10),1e-9);
    }
    @Test void absentPriorBreachAbstains() {
        var bars=setup(); bars.set(20,candle(20,"100","100","99","99",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }
    @Test void weakRecoveryOrRecoveryAboveMeanAbstains() {
        var bars=setup(); bars.set(21,candle(21,"95","96","95","96",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars.set(21,candle(21,"96","102","96","101",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }
    @Test void bearishBodyAndInadequateRewardAbstain() {
        var bars=setup(); bars.set(21,candle(21,"97.5","98","96.5","97",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars.set(21,candle(21,"96","99","96","98",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }
    @Test void zeroAtrAbstains() {
        var bars=setup();
        for(int i=0;i<22;i++) bars.set(i,candle(i,"100","100","100","100",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }
    @Test void nextBarDoesNotRepeatRecovery() {
        var bars=setup(); bars.add(candle(22,"97","98","96.5","97.5",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }
    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        int minimum=strategy.minimumCandles();
        assertTrue(strategy.evaluate(context(bars.subList(0,minimum-1),minimum-1)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(22*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars=setup(); bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(22*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<20;i++) bars.add(candle(i,"100","100.5","99.5","100",1000));
        bars.add(candle(20,"100","100","95","95",1000));
        bars.add(candle(21,"96.5","97.5","96.5","97",1000));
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
        var ctx=context(setup(),22);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-041",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("97"),new BigDecimal("95"),new BigDecimal("99.28"));
    }
}
