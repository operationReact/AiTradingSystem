package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayOvernightReversalResearchTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private static final LocalDate PRIOR = LocalDate.parse("2026-10-27");
    private final IntradayOvernightReversalResearch strategy = new IntradayOvernightReversalResearch();

    @Test void validRecoveryProducesDeterministicCandidate() {
        var candidate=eval(setup(),4).orElseThrow();
        assertEquals(candidate,eval(setup(),4).orElseThrow());
        assertEquals(IntradayOvernightReversalResearch.NAME,candidate.strategy());
        assertEquals(0,new BigDecimal("96.5").compareTo(candidate.referencePrice()));
        assertEquals(0,new BigDecimal("94.4").compareTo(candidate.suggestedStop()));
        assertEquals(0,new BigDecimal("102.5").compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("PRIOR_BEARISH_SESSION_CLOSE_NEAR_LOW", "GAP_DOWN_0_5_TO_3_PERCENT", "EARLY_FIRST_RECLAIM_OF_PRIOR_LOW_AND_OPENING_HIGH", "PRIOR_DAILY_MIDPOINT_TARGET_AT_LEAST_1R","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void priorSessionMustBeBearishAndCloseNearLow() {
        var ctx=context(setup(),4);
        assertTrue(strategy.evaluate(ctx,PRIOR,daily(PRIOR,1L,"95","110","95","96")).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR,daily(PRIOR,1L,"108","110","85","96")).isEmpty());
    }
    @Test void noGapAndExcessiveGapAbstain() {
        var bars=setup(); bars.set(0,candle(0,"96","96","94.5","95",1000));
        assertTrue(eval(bars,4).isEmpty());
        bars=setup(); bars.set(0,candle(0,"92","95.5","92","95",1000));
        assertTrue(eval(bars,4).isEmpty());
    }
    @Test void wickOnlyAndBearishBodyAbstain() {
        var bars=setup(); bars.set(3,candle(3,"95","97","95","95.5",1000));
        assertTrue(eval(bars,4).isEmpty());
        bars.set(3,candle(3,"97","97","95","96.5",1000));
        assertTrue(eval(bars,4).isEmpty());
    }
    @Test void repeatedOrLateReclaimAbstains() {
        var bars=setup(); bars.add(candle(4,"96.5","98","96","97",1000));
        assertTrue(eval(bars,5).isEmpty());
        bars=setup(); bars.removeLast();
        for(int i=3;i<12;i++) bars.add(candle(i,"95","95.4","94.6","95",1000));
        bars.add(candle(12,"95","97","95","96.5",1000));
        assertTrue(eval(bars,13).isEmpty());
    }

    @Test void missingWrongOrFutureDailySessionAbstains() {
        var ctx=context(setup(),4);
        assertTrue(strategy.evaluate(ctx,null,null).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR.minusDays(1),prior()).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR.plusDays(1),daily(PRIOR.plusDays(1),1L,"100","105","95","100")).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR,daily(PRIOR,2L,"100","105","95","100")).isEmpty());
    }
    @Test void stalePriorSessionAbstains() {
        var ctx=context(setup(),4);
        var day=PRIOR.minusDays(14);
        assertTrue(strategy.evaluate(ctx,day,daily(day,1L,"100","105","95","100")).isEmpty());
    }
    @Test void insufficientHistoryStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        assertTrue(eval(bars.subList(0,3),3).isEmpty());
        assertTrue(eval(bars,5).isEmpty());
        var ctx=new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(4*300L-1),bars);
        assertTrue(strategy.evaluate(ctx,PRIOR,prior()).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup(); bars.remove(1);
        assertTrue(eval(bars,4).isEmpty());
        bars=setup(); bars.set(1,bars.get(0));
        assertTrue(eval(bars,4).isEmpty());
        bars=setup(); bars.set(0,normal(0,"100",0));
        assertTrue(eval(bars,4).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars=setup(); var at=OPEN.plusSeconds(4*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars),PRIOR,prior()).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars),PRIOR,prior()).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars),PRIOR,prior()).isEmpty());
    }

    private Optional<ScanCandidate> eval(List<MarketCandle> bars,int elapsed) {
        return strategy.evaluate(context(bars,elapsed),PRIOR,prior());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        bars.add(candle(0,"95","95.5","94.5","95",1000));
        bars.add(candle(1,"95","95.3","94.4","94.8",1000));
        bars.add(candle(2,"94.8","95.4","94.6","95",1000));
        bars.add(candle(3,"95","97","95","96.5",1000));
        return bars;
    }

    private static MarketCandle prior() { return daily(PRIOR,1L,"108","110","95","96"); }

    private static MarketCandle daily(LocalDate day,long id,String open,String high,String low,String close) {
        var t=day.atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant();
        return new MarketCandle(day.toEpochDay(),id,"NSE","RELIANCE-EQ","2885",null,"ONE_DAY",t,
                new BigDecimal(open),new BigDecimal(high),new BigDecimal(low),new BigDecimal(close),
                10000,"TEST_FIXTURE",t.plusSeconds(86400));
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
}
