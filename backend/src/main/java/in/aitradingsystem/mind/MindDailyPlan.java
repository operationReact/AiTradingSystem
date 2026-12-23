package in.aitradingsystem.mind;

/**
 * Money rules of the daily PAPER plan, in paise. A fresh amount each session, no borrowing, a daily loss
 * limit, and part of a good day's profit protected. The benchmark is only reported: no trade is taken,
 * enlarged or rushed to reach it.
 */
final class MindDailyPlan {
    static final long CAPITAL=20_000_000, BENCHMARK=2_000_000, LOSS_LIMIT=600_000;
    static final long MAX_EQUITY_VALUE=5_000_000, EQUITY_RISK=100_000, PROTECT_FROM=500_000;
    static final int MAX_OPEN=3, MAX_TRADES=10;
    private static final double GST=1.18;
    private MindDailyPlan(){}

    record Day(long realized,long peak,long openValue,long openRisk,int open,int trades){
        /** Lowest result the day may still fall to: the loss limit, or half of the best profit once it is large enough. */
        long floor(){return peak>=PROTECT_FROM?Math.max(-LOSS_LIMIT,peak/2):-LOSS_LIMIT;}
        boolean allows(long value,long plannedLoss){
            return open<MAX_OPEN&&trades<MAX_TRADES&&value>0&&plannedLoss>0&&openValue+value<=CAPITAL+Math.min(0,realized)
                &&realized-openRisk-plannedLoss>=floor();
        }
        Day opened(long value,long plannedLoss){return new Day(realized,peak,openValue+value,openRisk+plannedLoss,open+1,trades+1);}
    }
    record Sized(int quantity,long value,long plannedLoss){}

    /** Upstox NSE equity intraday charges for one round trip (published rates, Dec 2026). */
    static long equityCharges(double buy,double sell){
        double brokerage=Math.min(2_000,buy*0.001)+Math.min(2_000,sell*0.001);
        double exchange=(buy+sell)*(0.0000297+0.000001+0.000001);
        return (long)Math.ceil((brokerage+exchange)*GST+sell*0.00025+buy*0.00003);
    }
    /**
     * Money one loss-limited option basket blocks: its worst loss, any premium received (which stays blocked)
     * and the exchange's 2% extreme-loss margin on every sold option, doubled on expiry day. Checked against
     * the NSE Clearing SPAN file of 23 Dec 2026: within 2% for spreads, butterflies and iron condors.
     */
    static long optionCapital(long maxLoss,long premiumReceived,long soldNotional,boolean expiryDay){
        return maxLoss+Math.max(0,premiumReceived)+soldNotional/50*(expiryDay?2:1);
    }

    /** Null when the trade is too small, or cannot pay more after charges than it can lose. */
    static Sized equity(boolean longSide,double price,double stop,double target,long capitalLeft){
        double perShare=longSide?price-stop:stop-price,gain=longSide?target-price:price-target;
        if(!(price>0)||!(perShare>0)||!(gain>0))return null;
        int quantity=(int)Math.min(Math.min(MAX_EQUITY_VALUE,capitalLeft)/(price*100),EQUITY_RISK/(perShare*100));
        if(quantity<1)return null;
        double entry=price*100*quantity;
        long loss=(long)Math.ceil(perShare*100*quantity)+charges(longSide,entry,stop*100*quantity);
        long win=(long)Math.floor(gain*100*quantity)-charges(longSide,entry,target*100*quantity);
        return win<loss?null:new Sized(quantity,(long)Math.ceil(entry),loss);
    }
    static long charges(boolean longSide,double entry,double exit){return longSide?equityCharges(entry,exit):equityCharges(exit,entry);}
}
