package in.aitradingsystem.mind;

/**
 * Money rules of the daily PAPER plan, in paise. A fresh amount each session, no borrowing, a daily loss
 * limit, and part of a good day's profit protected. At most one bought Nifty call or put and three stocks. The benchmark is only reported: no trade is taken,
 * enlarged or rushed to reach it.
 */
final class MindDailyPlan {
    static final long CAPITAL=10_000_000, BENCHMARK=1_000_000, LOSS_LIMIT=300_000;
    static final long MAX_EQUITY_VALUE=2_500_000, EQUITY_RISK=35_000, PROTECT_FROM=250_000;
    static final int MAX_OPTIONS=1, MAX_STOCKS=3;
    /**
     * Part of the loss limit stocks may not use while the day's option trade is still to come. On 24 Dec 2026
     * three early stock trades left too little room for a Nifty put, the plan's better-tested idea.
     */
    static final long OPTION_RESERVE=250_000;
    static final double MAX_DAY_MOVE=0.04;
    private static final double GST=1.18;
    private MindDailyPlan(){}

    record Day(long realized,long peak,long openValue,long openRisk,int options,int stocks){
        /** Lowest result the day may still fall to: the loss limit, or half of the best profit once it is large enough. */
        long floor(){return peak>=PROTECT_FROM?Math.max(-LOSS_LIMIT,peak/2):-LOSS_LIMIT;}
        boolean allows(boolean option,long value,long plannedLoss){
            return (option?options<MAX_OPTIONS:stocks<MAX_STOCKS)&&value>0&&plannedLoss>0&&openValue+value<=CAPITAL+Math.min(0,realized)
                &&realized-openRisk-plannedLoss>=floor()+(option||options>0?0:OPTION_RESERVE);
        }
        Day opened(boolean option,long value,long plannedLoss){
            return new Day(realized,peak,openValue+value,openRisk+plannedLoss,options+(option?1:0),stocks+(option?0:1));
        }
    }
    record Sized(int quantity,long value,long plannedLoss){}

    /** Upstox NSE equity intraday charges for one round trip (published rates, Dec 2026). */
    static long equityCharges(double buy,double sell){
        double brokerage=Math.min(2_000,buy*0.001)+Math.min(2_000,sell*0.001);
        double exchange=(buy+sell)*(0.0000297+0.000001+0.000001);
        return (long)Math.ceil((brokerage+exchange)*GST+sell*0.00025+buy*0.00003);
    }
    /** Stocks that already moved this far today are left alone: buying them lost in all 30 replays of 24 Dec 2026. */
    static boolean alreadyJumped(double price,double previousClose){
        return !(previousClose>0)||Math.abs(price/previousClose-1)>=MAX_DAY_MOVE;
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
