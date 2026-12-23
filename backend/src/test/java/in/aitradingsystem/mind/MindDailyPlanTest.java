package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MindDailyPlanTest {
    private static MindDailyPlan.Day day(long realized,long peak,long value,long risk,int open,int trades){
        return new MindDailyPlan.Day(realized,peak,value,risk,open,trades);
    }
    @Test void chargesMatchThePublishedUpstoxExample(){
        // Buy 100 at 500, sell at 520: brokerage 40, STT 13, stamp 1.50, exchange, SEBI and GST; about Rs 65.
        long paise=MindDailyPlan.equityCharges(5_000_000,5_200_000);
        assertTrue(paise>6_400&&paise<6_700,"charges "+paise);
    }
    @Test void equitySizeRespectsMoneyRiskAndWorthwhileReward(){
        var s=MindDailyPlan.equity(true,1000,980,1060,MindDailyPlan.CAPITAL);
        assertEquals(50,s.quantity());assertEquals(5_000_000,s.value());
        assertTrue(s.plannedLoss()>100_000);
        assertEquals(33,MindDailyPlan.equity(false,1000,1030,900,MindDailyPlan.CAPITAL).quantity());
        assertEquals(10,MindDailyPlan.equity(true,1000,980,1060,1_000_000).quantity());
        assertNull(MindDailyPlan.equity(true,1000,998,1003,MindDailyPlan.CAPITAL)); // charges eat the reward
        assertNull(MindDailyPlan.equity(true,60_000,59_000,63_000,MindDailyPlan.CAPITAL)); // one share is too expensive
        assertNull(MindDailyPlan.equity(true,1000,1000,1060,MindDailyPlan.CAPITAL));
    }
    @Test void optionCapitalMatchesTheExchangeMarginFile(){
        // 23 Dec 2026, one Nifty lot, 200-point wings, weekly expiry; NSE SPAN plus extreme-loss margin.
        assertClose(46_025,MindDailyPlan.optionCapital(762_100,537_900,166_075_000,false));   // bull put spread
        assertClose(78_363,MindDailyPlan.optionCapital(843_400,456_600,332_150_000,false));   // iron condor
        assertClose(144_731,MindDailyPlan.optionCapital(843_400,456_600,332_150_000,true));   // the same on expiry day
        assertClose(69_468,MindDailyPlan.optionCapital(310_100,-310_100,332_150_000,false));  // butterfly
        assertEquals(1_011_100,MindDailyPlan.optionCapital(1_011_100,-1_011_100,0,true));     // bought put
    }
    private static void assertClose(long rupees,long paise){
        assertTrue(Math.abs(paise/100.0-rupees)<=rupees*0.02,rupees+" vs "+paise/100);
    }
    @Test void neverBorrowsOrExceedsTheDailyLossLimit(){
        assertTrue(day(0,0,0,0,0,0).allows(14_500_000,600_000));
        assertFalse(day(0,0,0,0,0,0).allows(14_500_000,600_001));
        assertFalse(day(0,0,0,0,0,0).allows(20_000_001,100_000));
        assertFalse(day(-20_000,0,0,0,0,1).allows(1_100_000,590_000));
        assertFalse(day(0,0,0,560_000,1,1).allows(1_000_000,50_000));
        assertFalse(day(0,0,8_000_000,50_000,1,1).allows(12_500_000,50_000));
        assertFalse(day(0,0,0,0,3,3).allows(100_000,10_000));
        assertFalse(day(0,0,0,0,0,10).allows(100_000,10_000));
    }
    @Test void keepsHalfOfAGoodDay(){
        assertEquals(-600_000,day(400_000,400_000,0,0,0,1).floor());
        assertEquals(400_000,day(800_000,800_000,0,0,0,1).floor());
        assertTrue(day(800_000,800_000,0,0,0,1).allows(1_000_000,400_000));
        assertFalse(day(500_000,800_000,0,0,0,2).allows(1_000_000,110_000));
    }
}
