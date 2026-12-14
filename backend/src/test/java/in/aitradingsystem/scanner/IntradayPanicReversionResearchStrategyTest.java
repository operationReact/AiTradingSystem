package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayPanicReversionResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayPanicReversionResearchStrategy strategy = new IntradayPanicReversionResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var candidate=eval(setup(),12).orElseThrow();
        assertEquals(candidate,eval(setup(),12).orElseThrow());
        assertEquals(IntradayPanicReversionResearchStrategy.NAME,candidate.strategy());
        assertEquals(0,new BigDecimal("97.5").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("96").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("100").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("PANIC_RANGE_AT_LEAST_2X_PRIOR_MEAN", "PANIC_VOLUME_AT_LEAST_2X_PRIOR_MEAN", "FRESH_BULLISH_RECOVERY_ABOVE_PANIC_MIDPOINT", "PRE_SHOCK_CLOSE_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void insufficientPanicRangeAbstains() {
        var bars=setup(); bars.set(10,candle(10,"100","100","97","97",2000));
        assertTrue(eval(bars,12).isEmpty());
    }
    @Test void insufficientPanicOrRecoveryVolumeAbstains() {
        var bars=setup(); bars.set(10,candle(10,"100","100","94","94",1999));
        assertTrue(eval(bars,12).isEmpty());
        bars=setup(); bars.set(11,candle(11,"96","98","96","97.5",999));
        assertTrue(eval(bars,12).isEmpty());
    }
    @Test void weakBodyOrNoPriorRangeBreakAbstains() {
        var bars=setup(); bars.set(10,candle(10,"96","100","94","94",2000));
        assertTrue(eval(bars,12).isEmpty());
        bars=setup(); bars.set(1,candle(1,"100","101","93","100",1000));
        assertTrue(eval(bars,12).isEmpty());
    }
    @Test void midpointEqualityOrLowerLowAbstains() {
        var bars=setup(); bars.set(11,candle(11,"96","98","96","97",1000));
        assertTrue(eval(bars,12).isEmpty());
        bars.set(11,candle(11,"96","98","94","97.5",1000));
        assertTrue(eval(bars,12).isEmpty());
    }
    @Test void insufficientRewardOrBearishRecoveryAbstains() {
        var bars=setup(); bars.set(11,candle(11,"96","99","96","99",1000));
        assertTrue(eval(bars,12).isEmpty());
        bars.set(11,candle(11,"98","99","96","97.5",1000));
        assertTrue(eval(bars,12).isEmpty());
    }
    @Test void nextBarDoesNotRepeatRecovery() {
        var bars=setup(); bars.add(candle(12,"97.5","99","97","98",1000));
        assertTrue(eval(bars,13).isEmpty());
    }

    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(eval(bars.subList(0,11),11).isEmpty());
        assertTrue(eval(bars,13).isEmpty());
        var ctx=new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(12*300L-1),bars);
        assertTrue(strategy.evaluate(ctx).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(1);
        assertTrue(eval(bars,12).isEmpty());
        bars=setup(); bars.set(1,bars.get(0));
        assertTrue(eval(bars,12).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(eval(bars,12).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup(); var at=OPEN.plusSeconds(12*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private Optional<ScanCandidate> eval(List<MarketCandle> bars,int elapsed) {
        return strategy.evaluate(context(bars,elapsed));
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<10;i++) bars.add(normal(i,"100",1000));
        bars.add(candle(10,"100","100","94","94",2000));
        bars.add(candle(11,"96","98","96","97.5",1000));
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
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-046",IntradayDirectionalResearchScanner.Direction.LONG,context(setup(),12),new BigDecimal("97.5"),new BigDecimal("96"),new BigDecimal("100"));
    }
}
