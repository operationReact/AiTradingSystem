package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.util.List;

/**
 * Underlying-inventory reservation for physically settled (stock) option baskets.
 * Net short puts could oblige the account to take delivery (buy shares at the strike);
 * net short calls are already refused as unbounded by FnoBasketPayoff. Until a basket is
 * force-closed before expiry, a share of that delivery value is reserved in virtual cash.
 * DELIVERY_RESERVE_FRACTION is the configured reservation, not an exchange margin quote.
 */
final class MindOptionPhysicalSettlement {
    private MindOptionPhysicalSettlement() {}
    static final BigDecimal DELIVERY_RESERVE_FRACTION=new BigDecimal("0.50");

    /** Reserve in paise for the uncovered put-side delivery value of these legs. */
    static long deliveryReserve(List<FnoBasketPayoff.Leg> legs){
        if(legs==null)return 0;
        BigDecimal shortPuts=BigDecimal.ZERO,longPuts=BigDecimal.ZERO;
        for(var l:legs){
            if(l==null||!"PE".equals(l.type())||l.strike()==null)continue;
            var notional=l.strike().multiply(BigDecimal.valueOf(Math.abs((long)l.quantity())));
            if(l.quantity()<0)shortPuts=shortPuts.add(notional);else longPuts=longPuts.add(notional);
        }
        var uncovered=shortPuts.subtract(longPuts).max(BigDecimal.ZERO);
        return FnoBasketPayoff.paise(uncovered.multiply(DELIVERY_RESERVE_FRACTION));
    }
}
