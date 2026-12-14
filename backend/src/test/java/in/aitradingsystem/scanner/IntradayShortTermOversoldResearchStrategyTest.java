package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayShortTermOversoldResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayShortTermOversoldResearchStrategy strategy = new IntradayShortTermOversoldResearchStrategy();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var candidate=eval(setup(),9).orElseThrow();
        assertEquals(candidate,eval(setup(),9).orElseThrow());
        assertEquals(IntradayShortTermOversoldResearchStrategy.NAME,candidate.strategy());
        assertEquals(0,new BigDecimal("93.5").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("92.5").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("95").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_RSI2_CROSS_ABOVE_10", "RSI2_AT_MOST_50", "BULLISH_RECOVERY", "PRIOR_5_CLOSE_MEAN_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void rsi2UsesWilderSmoothing() {
        var bars=setup();
        assertEquals(0.0,SwingIndicators.rsi(bars,7,2),1e-9);
        assertEquals(100.0/3.0,SwingIndicators.rsi(bars,8,2),1e-9);
    }
    @Test void stillOversoldOrAlreadyOverextendedAbstains() {
        var bars=setup(); bars.set(8,candle(8,"93","94","92.5","93.05",1000));
        assertTrue(eval(bars,9).isEmpty());
        bars.set(8,candle(8,"93","96","93","95",1000));
        assertTrue(eval(bars,9).isEmpty());
    }
    @Test void bearishBodyOrInadequateRewardAbstains() {
        var bars=setup(); bars.set(8,candle(8,"94","94","93","93.5",1000));
        assertTrue(eval(bars,9).isEmpty());
        bars.set(8,candle(8,"93","94","90","93.5",1000));
        assertTrue(eval(bars,9).isEmpty());
    }
    @Test void monotonicRiseAndFlatPricesAbstain() {
        var bars=setup();
        for(int i=0;i<9;i++) bars.set(i,normal(i,Integer.toString(100+i),1000));
        assertTrue(eval(bars,9).isEmpty());
        for(int i=0;i<9;i++) bars.set(i,normal(i,"100",1000));
        assertTrue(eval(bars,9).isEmpty());
    }
    @Test void nextBarDoesNotRepeatRecovery() {
        var bars=setup(); bars.add(candle(9,"93.5","94","93","93.75",1000));
        assertTrue(eval(bars,10).isEmpty());
    }
    @Test void marketCloseAbstains() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<75;i++) bars.add(normal(i,"100",1000));
        assertTrue(eval(bars,75).isEmpty());
    }

    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(eval(bars.subList(0,7),7).isEmpty());
        assertTrue(eval(bars,10).isEmpty());
        var ctx=new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(9*300L-1),bars);
        assertTrue(strategy.evaluate(ctx).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(1);
        assertTrue(eval(bars,9).isEmpty());
        bars=setup(); bars.set(1,bars.get(0));
        assertTrue(eval(bars,9).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(eval(bars,9).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup(); var at=OPEN.plusSeconds(9*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private Optional<ScanCandidate> eval(List<MarketCandle> bars,int elapsed) {
        return strategy.evaluate(context(bars,elapsed));
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<8;i++) {
            var p=BigDecimal.valueOf(100-i);
            bars.add(candle(i,p.toPlainString(),p.add(new BigDecimal("0.5")).toPlainString(),p.subtract(new BigDecimal("0.5")).toPlainString(),p.toPlainString(),1000));
        }
        bars.add(candle(8,"93","94","93","93.5",1000));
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
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-044",IntradayDirectionalResearchScanner.Direction.LONG,context(setup(),9),new BigDecimal("93.5"),new BigDecimal("92.5"),new BigDecimal("95"));
    }
}
