package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayZScoreReversionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayZScoreReversionResearchStrategy strategy = new IntradayZScoreReversionResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var ctx=context(setup(),23);
        var candidate=strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),candidate.strategy());
        assertEquals(0,new BigDecimal("96.5").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("95.5").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("99.45").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("PRIOR_WINDOW_Z_AT_MOST_MINUS_2_5", "RECOVERY_Z_AT_LEAST_MINUS_1_5_BELOW_ZERO", "BULLISH_HIGHER_LOW", "PRIOR_WINDOW_MEAN_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void referenceWindowsExcludeObservation() {
        var bars=setup();
        assertEquals(100.0,SwingIndicators.sma(bars,20,20),1e-9);
        assertEquals(1.0,SwingIndicators.stdDev(bars,20,20),1e-9);
        assertEquals(99.45,SwingIndicators.sma(bars,21,20),1e-9);
        assertEquals(2.376446927663229,SwingIndicators.stdDev(bars,21,20),1e-9);
    }
    @Test void noExtremePriorZAbstains() {
        var bars=setup(); bars.set(21,normal(21,"98",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }
    @Test void weakOrOverextendedRecoveryAbstains() {
        var bars=setup(); bars.set(22,candle(22,"92","95","91","94",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        bars.set(22,candle(22,"96","101","95","100",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }
    @Test void lowerLowOrBearishBodyAbstains() {
        var bars=setup(); bars.set(22,candle(22,"95","97","89","96.5",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        bars.set(22,candle(22,"97","98","95.5","96.5",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }
    @Test void zeroVarianceAndInsufficientRewardAbstain() {
        var bars=setup();
        for(int i=0;i<21;i++) bars.set(i,normal(i,"100",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        bars=setup(); bars.set(22,candle(22,"95","98","91","96.5",1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }
    @Test void nextBarDoesNotRepeatRecovery() {
        var bars=setup(); bars.add(candle(23,"96.5","98","96","97",1000));
        assertTrue(strategy.evaluate(context(bars,24)).isEmpty());
    }
    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        int minimum=strategy.minimumCandles();
        assertTrue(strategy.evaluate(context(bars.subList(0,minimum-1),minimum-1)).isEmpty());
        assertTrue(strategy.evaluate(context(bars,24)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(23*300L-1),bars)).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        bars=setup(); bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(23*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<21;i++) bars.add(normal(i,i%2==0?"99":"101",1000));
        bars.add(candle(21,"99","100","90","90",1000));
        bars.add(candle(22,"95.5","97","95.5","96.5",1000));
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
        var ctx=context(setup(),23);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-040",IntradayDirectionalResearchScanner.Direction.LONG,ctx,new BigDecimal("96.5"),new BigDecimal("95.5"),new BigDecimal("99.45"));
    }
}
