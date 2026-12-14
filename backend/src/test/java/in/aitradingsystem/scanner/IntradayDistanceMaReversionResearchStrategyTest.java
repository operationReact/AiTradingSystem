package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayDistanceMaReversionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayDistanceMaReversionResearchStrategy strategy = new IntradayDistanceMaReversionResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var candidate=eval(setup(),22).orElseThrow();
        assertEquals(candidate,eval(setup(),22).orElseThrow());
        assertEquals(IntradayDistanceMaReversionResearchStrategy.NAME,candidate.strategy());
        assertEquals(0,new BigDecimal("97.5").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("96.5").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("99.8").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("PRIOR_CLOSE_AT_LEAST_3_PERCENT_BELOW_SMA20", "RECOVERY_1_TO_3_PERCENT_BELOW_PRIOR_SMA20", "BULLISH_HIGHER_LOW", "PRIOR_SMA20_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void exactReferenceMeanExcludesCurrentObservation() {
        var bars=setup();
        assertEquals(100.0,SwingIndicators.sma(bars,19,20),1e-9);
        assertEquals(99.8,SwingIndicators.sma(bars,20,20),1e-9);
        assertEquals(0,new BigDecimal("99.8").compareTo(eval(bars,22).orElseThrow().suggestedTarget()));
    }
    @Test void priorDiscountMustReachThreePercent() {
        var bars=setup(); bars.set(20,candle(20,"100","101","97","97.01",1000));
        assertTrue(eval(bars,22).isEmpty());
    }
    @Test void insufficientRecoveryOrOverextendedRecoveryAbstains() {
        var bars=setup(); bars.set(21,candle(21,"96","97","96","96.8",1000));
        assertTrue(eval(bars,22).isEmpty());
        bars.set(21,candle(21,"97","100","97","99",1000));
        assertTrue(eval(bars,22).isEmpty());
    }
    @Test void lowerLowOrBearishBodyAbstains() {
        var bars=setup(); bars.set(21,candle(21,"96","98","94","97.5",1000));
        assertTrue(eval(bars,22).isEmpty());
        bars.set(21,candle(21,"98","99","96.5","97.5",1000));
        assertTrue(eval(bars,22).isEmpty());
    }
    @Test void insufficientRewardToMeanAbstains() {
        var bars=setup(); bars.set(21,candle(21,"96","98","95.01","97.5",1000));
        assertTrue(eval(bars,22).isEmpty());
    }
    @Test void nextBarDoesNotRepeatRecovery() {
        var bars=setup(); bars.add(candle(22,"97.5","99","97","98",1000));
        assertTrue(eval(bars,23).isEmpty());
    }

    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(eval(bars.subList(0,21),21).isEmpty());
        assertTrue(eval(bars,23).isEmpty());
        var ctx=new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(22*300L-1),bars);
        assertTrue(strategy.evaluate(ctx).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(1);
        assertTrue(eval(bars,22).isEmpty());
        bars=setup(); bars.set(1,bars.get(0));
        assertTrue(eval(bars,22).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(eval(bars,22).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup(); var at=OPEN.plusSeconds(22*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private Optional<ScanCandidate> eval(List<MarketCandle> bars,int elapsed) {
        return strategy.evaluate(context(bars,elapsed));
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<20;i++) bars.add(normal(i,"100",1000));
        bars.add(candle(20,"100","101","95","96",1000));
        bars.add(candle(21,"96.5","98","96.5","97.5",1000));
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
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-045",IntradayDirectionalResearchScanner.Direction.LONG,context(setup(),22),new BigDecimal("97.5"),new BigDecimal("96.5"),new BigDecimal("99.8"));
    }
}
