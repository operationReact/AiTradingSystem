package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MindDailyPlanTest {
    private static MindDailyPlan.Day day(long realized,long peak,long value,long risk,int options,int stocks){
        return new MindDailyPlan.Day(realized,peak,value,risk,options,stocks);
    }
    @Test void chargesMatchThePublishedUpstoxExample(){
        // Buy 100 at 500, sell at 520: brokerage 40, STT 13, stamp 1.50, exchange, SEBI and GST; about Rs 65.
        long paise=MindDailyPlan.equityCharges(5_000_000,5_200_000);
        assertTrue(paise>6_400&&paise<6_700,"charges "+paise);
    }
    @Test void equitySizeRespectsMoneyRiskAndWorthwhileReward(){
        var s=MindDailyPlan.equity(true,1000,980,1060,MindDailyPlan.CAPITAL);
        assertEquals(17,s.quantity());assertEquals(1_700_000,s.value());
        assertTrue(s.plannedLoss()>34_000&&s.plannedLoss()<45_000);
        assertEquals(11,MindDailyPlan.equity(false,1000,1030,900,MindDailyPlan.CAPITAL).quantity());
        assertEquals(10,MindDailyPlan.equity(true,1000,980,1060,1_000_000).quantity());
        assertNull(MindDailyPlan.equity(true,1000,998,1003,MindDailyPlan.CAPITAL)); // charges eat the reward
        assertNull(MindDailyPlan.equity(true,30_000,29_000,33_000,MindDailyPlan.CAPITAL)); // one share is too expensive
        assertNull(MindDailyPlan.equity(true,1000,1000,1060,MindDailyPlan.CAPITAL));
    }
    @Test void leavesStocksThatAlreadyJumped(){
        assertFalse(MindDailyPlan.alreadyJumped(103.9,100));
        assertTrue(MindDailyPlan.alreadyJumped(104.1,100));
        assertTrue(MindDailyPlan.alreadyJumped(95.9,100));
        assertTrue(MindDailyPlan.alreadyJumped(100,0)); // unknown previous close
    }
    @Test void oneOptionThreeStocksAndTheDailyLossLimit(){
        assertTrue(day(0,0,0,0,0,0).allows(true,1_000_000,300_000));
        assertFalse(day(0,0,0,0,0,0).allows(true,1_000_000,300_001));
        assertFalse(day(0,0,0,0,1,0).allows(true,1_000_000,50_000));
        assertTrue(day(0,0,0,0,1,2).allows(false,1_000_000,50_000));
        assertFalse(day(0,0,0,0,0,3).allows(false,1_000_000,50_000));
        assertTrue(day(0,0,0,0,0,0).allows(false,1_000_000,50_000));      // leaves Rs 2,500 for the option
        assertFalse(day(0,0,0,40_000,0,1).allows(false,1_000_000,40_000));
        assertTrue(day(0,0,0,40_000,0,1).allows(true,1_000_000,199_600));  // the put missed on 24 Dec
        assertFalse(day(-280_000,0,0,0,0,1).allows(false,1_000_000,50_000));
        assertFalse(day(0,0,0,280_000,1,0).allows(false,1_000_000,50_000));
        assertFalse(day(0,0,9_500_000,0,0,1).allows(false,1_000_000,50_000));
    }
    @Test void keepsHalfOfAGoodDay(){
        assertEquals(-300_000,day(200_000,200_000,0,0,0,1).floor());
        assertEquals(200_000,day(400_000,400_000,0,0,0,1).floor());
        assertTrue(day(400_000,400_000,0,0,0,1).allows(true,1_000_000,200_000));
        assertFalse(day(250_000,400_000,0,0,1,2).allows(false,1_000_000,60_000));
    }
}
