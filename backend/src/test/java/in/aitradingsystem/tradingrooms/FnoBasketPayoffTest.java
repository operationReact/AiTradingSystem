package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FnoBasketPayoffTest {
    private static FnoBasketPayoff.Leg leg(String key,String type,int strike,int qty,String bid,String ask) {
        return new FnoBasketPayoff.Leg(key,type,BigDecimal.valueOf(strike),qty,new BigDecimal(bid),new BigDecimal(ask));
    }
    @Test void debitSpreadUsesAskToBuyAndBidToSellAndReservesMaxLoss() {
        var legs=List.of(leg("a","CE",100,10,"9","10"),leg("b","CE",120,-10,"4","5"));
        var entry=FnoBasketPayoff.cash(legs,false);
        assertEquals(-6000,entry.flow()); assertEquals(7,entry.fees());
        assertEquals(6014,FnoBasketPayoff.maxLoss(legs));
        assertEquals(4000,FnoBasketPayoff.cash(legs,true).flow());
    }
    @Test void creditSpreadReservesWidthLessCreditIncludingFees() {
        var legs=List.of(leg("a","PE",100,10,"1","2"),leg("b","PE",120,-10,"7","8"));
        assertEquals(15010,FnoBasketPayoff.maxLoss(legs));
    }
    @Test void uncoveredShortCallsAndDuplicateLegsFailClosed() {
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(List.of(leg("a","CE",100,-10,"9","10"))));
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(List.of(leg("a","CE",100,10,"9","10"),leg("a","CE",120,-10,"4","5"))));
    }
}
