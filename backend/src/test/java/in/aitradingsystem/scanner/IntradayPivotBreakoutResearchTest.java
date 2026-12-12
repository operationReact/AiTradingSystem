package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayPivotBreakoutResearchTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private static final LocalDate PRIOR = LocalDate.parse("2026-10-27");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final IntradayPivotBreakoutResearch strategy = new IntradayPivotBreakoutResearch();

    @Test void firstR1BreakoutProducesDeterministicCandidate() {
        var ctx=context(setup(),11);
        var daily=daily(PRIOR,1L,"100");
        var candidate=strategy.evaluate(ctx,PRIOR,daily).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx,PRIOR,daily).orElseThrow());
        assertEquals(IntradayPivotBreakoutResearch.NAME,candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(107).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(100).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(121).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FIRST_SESSION_CLOSE_ABOVE_CLASSIC_R1",
                "PRIOR_COMPLETED_DAILY_PIVOT","PRIOR_VOLUME_CONFIRMED","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void exactFractionalResistanceIsNotRoundedBeforeComparison() {
        var bars=setup();
        var daily=daily(PRIOR,1L,"101");
        bars.set(10,candle(10,"103","108","102","105.66",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
        bars.set(10,candle(10,"103","108","102","105.67",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isPresent());
    }

    @Test void equalResistanceAndWickOnlyBreakoutAbstain() {
        var bars=setup();
        bars.set(10,candle(10,"103","108","102","105",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily(PRIOR,1L,"100")).isEmpty());
    }

    @Test void lowVolumeBearishBodyAndPivotUndercutAbstain() {
        var bars=setup();
        var daily=daily(PRIOR,1L,"100");
        bars.set(10,candle(10,"103","108","102","107",999));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
        bars.set(10,candle(10,"108","109","102","107",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
        bars.set(10,candle(10,"103","108","100","107",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
    }

    @Test void earlierBreakoutPreventsRepeatEvenAfterRetest() {
        var bars=setup();
        bars.set(3,candle(3,"103","108","102","107",1000));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily(PRIOR,1L,"100")).isEmpty());
    }

    @Test void missingMismatchedAndFuturePriorSessionAbstain() {
        var ctx=context(setup(),11);
        assertTrue(strategy.evaluate(ctx,null,null).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR,daily(PRIOR.minusDays(1),1L,"100")).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR.plusDays(1),daily(PRIOR.plusDays(1),1L,"100")).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR.plusDays(2),daily(PRIOR.plusDays(2),1L,"100")).isEmpty());
        assertTrue(strategy.evaluate(ctx,PRIOR.minusDays(8),daily(PRIOR.minusDays(8),1L,"100")).isEmpty());
    }

    @Test void priorDailyWrongInstrumentAbstains() {
        assertTrue(strategy.evaluate(context(setup(),11),PRIOR,daily(PRIOR,2L,"100")).isEmpty());
    }

    @Test void insufficientWarmupStaleAndIncompleteBarsAbstain() {
        var bars=setup();
        var daily=daily(PRIOR,1L,"100");
        assertTrue(strategy.evaluate(context(bars.subList(0,10),10),PRIOR,daily).isEmpty());
        assertTrue(strategy.evaluate(context(bars,12),PRIOR,daily).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(11*300L-1),bars),PRIOR,daily).isEmpty());
    }

    @Test void gapsDuplicatesAndZeroVolumeAbstain() {
        var bars=setup();
        var daily=daily(PRIOR,1L,"100");
        bars.remove(4);
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
        bars=setup();
        bars.set(4,bars.get(3));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
        bars=setup();
        bars.set(0,candle(0,"103","104","102","103",0));
        assertTrue(strategy.evaluate(context(bars,11),PRIOR,daily).isEmpty());
    }

    @Test void wrongVenueIntervalAndMarketCloseAbstain() {
        var bars=setup();
        var daily=daily(PRIOR,1L,"100");
        var at=OPEN.plusSeconds(11*300L);
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars),PRIOR,daily).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars),PRIOR,daily).isEmpty());
        var close=new ArrayList<MarketCandle>();
        for(int i=0;i<74;i++) close.add(candle(i,"103","104","102","103",1000));
        close.add(candle(74,"103","108","102","107",1000));
        assertTrue(strategy.evaluate(context(close,75),PRIOR,daily).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<10;i++) bars.add(candle(i,"103","104","102","103",1000));
        bars.add(candle(10,"103","108","102","107",1000));
        return bars;
    }

    private static MarketCandle daily(LocalDate day,long id,String close) {
        var t=day.atStartOfDay(IST).toInstant();
        return new MarketCandle(day.toEpochDay(),id,"NSE","RELIANCE-EQ","2885",null,
                "ONE_DAY",t,new BigDecimal("100"),new BigDecimal("105"),new BigDecimal("95"),
                new BigDecimal(close),10000,"TEST_FIXTURE",t.plusSeconds(86400));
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
