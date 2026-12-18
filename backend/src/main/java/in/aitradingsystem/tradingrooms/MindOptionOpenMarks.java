package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.util.List;

/**
 * Unrealized P&L of an open basket marked to what closing it now would realise:
 * each open leg at its executable side (sell longs at bid, buy shorts at ask),
 * less the same virtual close fee the exit uses. Any leg without a fresh two-sided
 * quote makes the mark unavailable rather than partial.
 */
final class MindOptionOpenMarks {
    private MindOptionOpenMarks() {}
    record LegMark(String instrumentKey,String type,BigDecimal strike,int quantity,BigDecimal entryPrice,BigDecimal bid,BigDecimal ask) {}
    record Mark(Long unrealizedPaise,Long closeValuePaise,String status) {}

    /** realisedNet: entry and adjustment cash after fees already booked on the basket. */
    static Mark mark(long realisedNet,List<LegMark> open){
        if(open==null||open.isEmpty())return new Mark(null,null,"NO_OPEN_LEGS");
        try{
            var legs=new java.util.ArrayList<FnoBasketPayoff.Leg>();
            for(var l:open){
                if(l.bid()==null||l.ask()==null||l.bid().signum()<=0||l.ask().compareTo(l.bid())<0)return new Mark(null,null,"QUOTE_UNAVAILABLE");
                legs.add(new FnoBasketPayoff.Leg(l.instrumentKey(),l.type(),l.strike(),l.quantity(),l.bid(),l.ask()));
            }
            var close=FnoBasketPayoff.cash(legs,true);
            long value=close.net();
            return new Mark(Math.addExact(realisedNet,value),value,"MARKED_TO_EXECUTABLE_QUOTES");
        }catch(IllegalArgumentException|ArithmeticException invalid){return new Mark(null,null,"MARK_INVALID");}
    }
}
