package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionPositionManagerTest {
    private static final Instant NOW=Instant.parse("2026-12-17T06:00:00Z");
    private static final int LOT=65;

    private static CustomerPaperFnoMarketController.Leg leg(String key,String side,double delta,double bid,double ask,Instant at){
        return new CustomerPaperFnoMarketController.Leg(key,key,side,LOT,new BigDecimal("0.05"),
            BigDecimal.valueOf(bid),BigDecimal.valueOf(ask),at,at.plusMillis(200),true,true,null,null,null,
            new BigDecimal("14"),BigDecimal.valueOf(delta),new BigDecimal("-5"),new BigDecimal("0.001"),new BigDecimal("8"));
    }
    /** Strike -> {call delta, put delta}. Prices are tight and fresh. */
    private static List<CustomerPaperFnoMarketController.Strike> chain(Map<Integer,double[]> deltas,Instant at){
        var rows=new ArrayList<CustomerPaperFnoMarketController.Strike>();
        new TreeMap<>(deltas).forEach((k,d)->rows.add(new CustomerPaperFnoMarketController.Strike(BigDecimal.valueOf(k),
            leg("CE"+k,"CE",d[0],100,101,at),leg("PE"+k,"PE",d[1],100,101,at))));
        return rows;
    }
    private static Map<Integer,double[]> standard(){
        var m=new HashMap<Integer,double[]>();
        m.put(23700,new double[]{0.85,-0.05});m.put(23800,new double[]{0.80,-0.12});m.put(23900,new double[]{0.72,-0.20});
        m.put(24000,new double[]{0.62,-0.30});m.put(24100,new double[]{0.55,-0.38});m.put(24200,new double[]{0.42,-0.50});
        m.put(24300,new double[]{0.27,-0.60});m.put(24400,new double[]{0.15,-0.70});
        return m;
    }
    private static MindOptionPositionManager.Held held(String key,String type,int strike,int qty,double entry){
        return new MindOptionPositionManager.Held(key,type,BigDecimal.valueOf(strike),qty,BigDecimal.valueOf(entry));
    }

    @Test void shortLegAtHalfDeltaIsRolledToTheListedQuarterDeltaStrike(){
        var d=MindOptionPositionManager.decide("strategy.STR-195",
            List.of(held("CE24100","CE",24100,-LOT,80),held("PE23900","PE",23900,-LOT,80)),chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW);
        assertEquals("ROLL_SHORT_STRIKE",d.kind());
        assertEquals(2,d.trades().size());
        var close=d.trades().get(0);var open=d.trades().get(1);
        assertTrue(close.closesHeld());assertEquals("CE24100",close.key());assertEquals(LOT,close.quantity());
        assertEquals(0,close.price().compareTo(BigDecimal.valueOf(101)),"buy back at the ask");
        assertEquals("CE24300",open.key());assertEquals(-LOT,open.quantity());
        assertEquals(0,open.price().compareTo(BigDecimal.valueOf(100)),"sell at the bid");
        assertTrue(d.deltaAfter().abs().compareTo(d.deltaBefore().abs())<0);
    }

    @Test void moderateNetDeltaIsHedgedWithOneLongLotThatRecentresIt(){
        var d=MindOptionPositionManager.decide("strategy.STR-195",
            List.of(held("CE24200","CE",24200,-LOT,80),held("PE23700","PE",23700,-LOT,80)),chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW);
        // -65*0.42 + 65*0.05 = -24.05 shares: between 0.35 and 0.65 lots, so buy a call.
        assertEquals("DELTA_HEDGE",d.kind());
        var t=d.trades().getFirst();
        assertEquals("CE",t.type());assertEquals(LOT,t.quantity());assertFalse(t.closesHeld());
        assertEquals("CE24300",t.key(),"0.27 delta is nearest the 0.37 needed among unheld calls");
        assertTrue(d.deltaAfter().abs().compareTo(d.deltaBefore().abs())<0);
    }

    @Test void deltaInsideToleranceOrInExitZoneIsNotAdjusted(){
        var inside=MindOptionPositionManager.decide("strategy.STR-195",
            List.of(held("CE24400","CE",24400,-LOT,80),held("PE23800","PE",23800,-LOT,80)),chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW);
        assertEquals("NET_DELTA_WITHIN_TOLERANCE",inside.reason());
        // Two short 0.42 calls: -54.6 + 3.25 = -51.35 shares, beyond 0.65 lots; the drift exit owns this.
        var exit=MindOptionPositionManager.decide("strategy.STR-195",
            List.of(held("CE24200","CE",24200,-2*LOT,80),held("PE23700","PE",23700,-LOT,80)),
            chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW);
        assertEquals("NET_DELTA_EXIT_ZONE",exit.reason());
        assertFalse(exit.actionable());
    }

    @Test void longStraddleRealisesTheWinningLegAndRebuysNearAtm(){
        var m=standard();m.put(24000,new double[]{0.75,-0.25});
        var rows=chain(m,NOW.minusSeconds(2));
        var d=MindOptionPositionManager.decide("strategy.STR-192",
            List.of(held("CE24000","CE",24000,LOT,90),held("PE24000","PE",24000,LOT,90)),rows,0,Set.of(),NOW);
        assertEquals("GAMMA_SCALP",d.kind());
        assertEquals("CE24000",d.trades().get(0).key());assertEquals(-LOT,d.trades().get(0).quantity());
        assertEquals("CE24100",d.trades().get(1).key(),"0.55 is the listed call nearest 0.50");
        assertEquals(LOT,d.trades().get(1).quantity());
        var losing=MindOptionPositionManager.decide("strategy.STR-192",
            List.of(held("CE24000","CE",24000,LOT,150),held("PE24000","PE",24000,LOT,90)),rows,0,Set.of(),NOW);
        assertEquals("SCALP_LEG_NOT_IN_PROFIT",losing.reason());
    }

    @Test void staleGreeksLimitsAndUndefinedStrategiesNeverAdjust(){
        var heldLegs=List.of(held("CE24100","CE",24100,-LOT,80),held("PE23900","PE",23900,-LOT,80));
        assertEquals("ADJUSTMENT_GREEKS_OR_QUOTES_UNAVAILABLE",MindOptionPositionManager.decide("strategy.STR-195",heldLegs,
            chain(standard(),NOW.minusSeconds(60)),0,Set.of(),NOW).reason());
        assertEquals("ADJUSTMENT_LIMIT_REACHED",MindOptionPositionManager.decide("strategy.STR-195",heldLegs,
            chain(standard(),NOW.minusSeconds(2)),MindOptionPositionManager.MAX_ADJUSTMENTS,Set.of(),NOW).reason());
        assertEquals("ADJUSTMENT_NOT_DEFINED_FOR_STRATEGY",MindOptionPositionManager.decide("strategy.STR-198",heldLegs,
            chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW).reason());
    }

    @Test void aContractOnceHeldIsNeverReopened(){
        var d=MindOptionPositionManager.decide("strategy.STR-195",
            List.of(held("CE24100","CE",24100,-LOT,80),held("PE23900","PE",23900,-LOT,80)),chain(standard(),NOW.minusSeconds(2)),
            1,Set.of("CE24300"),NOW);
        assertEquals("ROLL_SHORT_STRIKE",d.kind());
        assertNotEquals("CE24300",d.trades().get(1).key());
    }

    @Test void portfolioGateBlocksOnlyEntriesThatWorsenExcessDelta(){
        var limit=BigDecimal.valueOf(65);
        assertTrue(MindOptionPositionManager.portfolioAllows(BigDecimal.valueOf(10),BigDecimal.valueOf(30),limit));
        assertFalse(MindOptionPositionManager.portfolioAllows(BigDecimal.valueOf(50),BigDecimal.valueOf(30),limit));
        assertTrue(MindOptionPositionManager.portfolioAllows(BigDecimal.valueOf(80),BigDecimal.valueOf(-30),limit));
        assertFalse(MindOptionPositionManager.portfolioAllows(null,BigDecimal.ONE,limit));
    }

    @Test void chargesFollowThePublishedSchedule(){
        var schedule=new MindOptionChargeSchedule(2000);
        // Sell 10 lots of 65 at Rs 100: premium Rs 65,000.
        var sell=schedule.charges(List.of(new MindOptionChargeSchedule.Trade(6_500_000,false)));
        assertEquals(9750,sell.stt(),"0.15% STT = Rs 97.50");
        assertEquals(2309,sell.exchange());assertEquals(7,sell.sebi());assertEquals(0,sell.stamp());
        assertEquals(777,sell.gst());assertEquals(14843,sell.total());
        var buy=schedule.charges(List.of(new MindOptionChargeSchedule.Trade(6_500_000,true)));
        assertEquals(0,buy.stt());assertEquals(195,buy.stamp());
        assertEquals(sell.total(),schedule.total(1,0,6_500_000));assertEquals(buy.total(),schedule.total(1,6_500_000,0));
        assertThrows(IllegalArgumentException.class,()->schedule.charges(List.of()));
    }

    @Test void requiredLockIncludesWhatTheBasketHasAlreadyRealised(){
        var legs=List.of(new FnoBasketPayoff.Leg("CE24100","CE",BigDecimal.valueOf(24100),LOT,BigDecimal.valueOf(100),BigDecimal.valueOf(101)),
            new FnoBasketPayoff.Leg("PE24000","PE",BigDecimal.valueOf(24000),LOT,BigDecimal.valueOf(100),BigDecimal.valueOf(101)));
        long afterLoss=FnoBasketPayoff.requiredLock(legs,-1_300_000);
        long afterGain=FnoBasketPayoff.requiredLock(legs,-1_000_000);
        // Worst expiry value of the long strangle is zero between strikes, so the lock is the realised outflow plus close fees.
        assertTrue(afterLoss>1_300_000&&afterLoss<1_310_000,""+afterLoss);
        assertEquals(300_000,afterLoss-afterGain);
        var shortCalls=List.of(new FnoBasketPayoff.Leg("CE24100","CE",BigDecimal.valueOf(24100),-LOT,BigDecimal.valueOf(100),BigDecimal.valueOf(101)));
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.requiredLock(shortCalls,0));
    }

    @Test void ironCondorRollsTheTestedVerticalOutAndKeepsFourLegs(){
        var held=List.of(held("PE23700","PE",23700,LOT,5),held("PE23900","PE",23900,-LOT,20),
            held("CE24100","CE",24100,-LOT,60),held("CE24200","CE",24200,LOT,30));
        var d=MindOptionPositionManager.decide("strategy.STR-196",held,chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW);
        assertEquals("ROLL_SHORT_STRIKE",d.kind());assertEquals("TESTED_VERTICAL_ROLLED_OUT",d.reason());
        assertEquals(List.of("CE24100","CE24200","CE24300","CE24400"),d.trades().stream().map(MindOptionPositionManager.Trade::key).toList());
        assertEquals(List.of(LOT,-LOT,-LOT,LOT),d.trades().stream().map(MindOptionPositionManager.Trade::quantity).toList());
        assertTrue(d.trades().get(0).closesHeld()&&d.trades().get(1).closesHeld());
        // Untested condor: nothing to do.
        var calm=List.of(held("PE23700","PE",23700,LOT,5),held("PE23800","PE",23800,-LOT,20),
            held("CE24300","CE",24300,-LOT,60),held("CE24400","CE",24400,LOT,30));
        assertEquals("NO_TESTED_SHORT_LEG",MindOptionPositionManager.decide("strategy.STR-196",calm,chain(standard(),NOW.minusSeconds(2)),0,Set.of(),NOW).reason());
    }
}
