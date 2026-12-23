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
        assertEquals(-6000,entry.flow());
        assertEquals(4732,entry.fees()); // two Rs 20 orders, exchange charge, sell-side STT and GST
        assertEquals(15464,FnoBasketPayoff.maxLoss(legs));
        assertEquals(4000,FnoBasketPayoff.cash(legs,true).flow());
    }
    @Test void creditSpreadReservesWidthLessCreditIncludingFees() {
        var legs=List.of(leg("a","PE",100,10,"1","2"),leg("b","PE",120,-10,"7","8"));
        assertEquals(24470,FnoBasketPayoff.maxLoss(legs));
    }
    @Test void cashSettlementUsesIntrinsicAndHandlesWorthlessLegs() {
        var legs=List.of(new FnoBasketPayoff.SettlementLeg("CE",BigDecimal.valueOf(100),10),
            new FnoBasketPayoff.SettlementLeg("CE",BigDecimal.valueOf(120),-10));
        var expiry=FnoBasketPayoff.settle(legs,BigDecimal.valueOf(110));
        assertEquals(10000,expiry.flow());
        assertEquals(15,expiry.fees()); // STT on the exercised long leg
        assertEquals(new FnoBasketPayoff.Cash(0,0),FnoBasketPayoff.settle(legs,BigDecimal.valueOf(90)));
        assertEquals(20000,FnoBasketPayoff.settle(legs,BigDecimal.valueOf(150)).flow());
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.settle(legs,BigDecimal.ZERO));
    }
    @Test void shortPutSettlementIsDebit() {
        var legs=List.of(new FnoBasketPayoff.SettlementLeg("PE",BigDecimal.valueOf(100),-10));
        assertEquals(-10000,FnoBasketPayoff.settle(legs,BigDecimal.valueOf(90)).flow());
    }
    @Test void uncoveredShortCallsAndDuplicateLegsFailClosed() {
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(List.of(leg("a","CE",100,-10,"9","10"))));
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(List.of(leg("a","CE",100,10,"9","10"),leg("a","CE",120,-10,"4","5"))));
    }
}
