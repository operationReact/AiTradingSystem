package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Conservative execution model for PAPER quote closes and adjustment trades.
 * Quantity up to the displayed top-of-book size fills at the touch. Any shortfall
 * is assumed to walk a synthetic book one tick worse per further displayed-size
 * chunk (one tick worse in total when the displayed size is unknown). Prices are
 * rounded against the trader to the tick. This models partial top-of-book
 * liquidity as price impact; the basket still closes atomically.
 */
final class MindOptionFillModel {
    private MindOptionFillModel() {}
    /** NSE equity/index option tick (instrument master tick 5 paise). */
    static final BigDecimal DEFAULT_TICK=new BigDecimal("0.05");

    record Fill(BigDecimal price,long shortfall) {}

    static Fill fill(BigDecimal touch,Long displayed,long quantity,boolean buy,BigDecimal tick){
        if(touch==null||touch.signum()<=0||quantity<=0)throw new IllegalArgumentException("INVALID_FILL_INPUT");
        var t=tick==null||tick.signum()<=0?DEFAULT_TICK:tick;
        if(displayed!=null&&displayed>=quantity)return new Fill(touch,0);
        BigDecimal notional;
        long shortfall;
        if(displayed==null||displayed<=0){
            shortfall=quantity;
            notional=step(touch,t,1,buy).multiply(BigDecimal.valueOf(quantity));
        }else{
            shortfall=quantity-displayed;
            notional=touch.multiply(BigDecimal.valueOf(displayed));
            long remaining=shortfall;int level=1;
            while(remaining>0){
                long chunk=Math.min(remaining,displayed);
                notional=notional.add(step(touch,t,level,buy).multiply(BigDecimal.valueOf(chunk)));
                remaining-=chunk;level=Math.min(level+1,1000);
            }
        }
        var average=notional.divide(BigDecimal.valueOf(quantity),8,RoundingMode.HALF_UP);
        // Round against the trader to a valid tick, never below one tick for a sale.
        var ticks=average.divide(t,0,buy?RoundingMode.CEILING:RoundingMode.FLOOR);
        var price=ticks.multiply(t).max(t);
        return new Fill(price,shortfall);
    }
    private static BigDecimal step(BigDecimal touch,BigDecimal tick,int levels,boolean buy){
        var moved=buy?touch.add(tick.multiply(BigDecimal.valueOf(levels))):touch.subtract(tick.multiply(BigDecimal.valueOf(levels)));
        return moved.max(tick);
    }
}
