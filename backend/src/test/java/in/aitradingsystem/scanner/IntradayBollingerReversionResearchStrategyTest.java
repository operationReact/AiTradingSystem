package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayBollingerReversionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayBollingerReversionResearchStrategy strategy = new IntradayBollingerReversionResearchStrategy();

    @Test void lowerBandRecoveryProducesDeterministicMeanTarget() {
        var ctx=context(setup(),22);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("94.5").compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(90).compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("99.22").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_RECOVERY_ABOVE_LOWER_BOLLINGER_BAND",
                "BULLISH_RECOVERY_BELOW_20_BAR_MEAN","MEAN_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void bandsUsePopulationDeviationAndExcludeFutureBars() {
        var bars=setup();
        assertEquals(99.5,SwingIndicators.sma(bars,20,20),1e-9);
        assertEquals(Math.sqrt(4.75),SwingIndicators.stdDev(bars,20,20),1e-9);
        assertEquals(99.225,SwingIndicators.sma(bars,21,20),1e-9);
        double before=SwingIndicators.stdDev(bars,21,20);
        bars.add(candle(22,"94.5","140","94","139",1000));
        assertEquals(before,SwingIndicators.stdDev(bars,21,20),1e-9);
    }

    @Test void recoveryStillBelowLowerBandAbstains() {
        var bars=setup();
        bars.set(21,candle(21,"91","94.5","90.5","94",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void inadequateRewardToActualMeanAbstains() {
        var bars=setup();
        bars.set(21,candle(21,"93","96","92","95",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void recoveryBeyondMeanAndBearishOrFlatBodyAbstain() {
        var bars=setup();
        bars.set(21,candle(21,"92","102","91","101",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars.set(21,candle(21,"95","96","92","94.5",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars.set(21,candle(21,"94.5","96","92","94.5",1000));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void recoveryDoesNotRepeatWithoutFreshBreach() {
        var bars=setup();
        bars.add(candle(22,"94.5","96","94","95",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }

    @Test void zeroVarianceAndInsufficientHistoryAbstain() {
        var bars=setup();
        for(int i=0;i<22;i++) bars.set(i,normal(i));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        assertTrue(strategy.evaluate(context(bars.subList(0,20),20)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(22*300L-1),bars)).isEmpty());
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,"100","101","99","100",0));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void wrongVenueIntervalInstrumentAndMarketCloseAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(22*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<73;i++) close.add(normal(i));
        close.add(candle(73,"100","101","90","90",1000));
        close.add(candle(74,"92","95","91","94.5",1000));
        assertTrue(strategy.evaluate(context(close,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<20;i++) bars.add(normal(i));
        bars.add(candle(20,"100","101","90","90",1000));
        bars.add(candle(21,"92","95","91","94.5",1000));
        return bars;
    }

    private static MarketCandle normal(int i) {
        return candle(i,"100","101","99","100",1000);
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
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-038",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("94.5"),BigDecimal.valueOf(90),new BigDecimal("99.22"));
    }
}
