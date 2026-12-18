package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FnoBasketPlanAdvancedTest {
    private static CustomerPaperFnoMarketController.Leg leg(String key,String side){
        return new CustomerPaperFnoMarketController.Leg(key,key,side,65,BigDecimal.valueOf(.05),
            BigDecimal.TEN,BigDecimal.valueOf(11),null,null,true,true,null,null,null,null,null,null,null,null);
    }
    private static List<CustomerPaperFnoMarketController.Strike> chain(String prefix){
        var rows=new ArrayList<CustomerPaperFnoMarketController.Strike>();
        for(int strike=80;strike<=120;strike+=10)rows.add(new CustomerPaperFnoMarketController.Strike(
            BigDecimal.valueOf(strike),leg(prefix+strike+"CE","CE"),leg(prefix+strike+"PE","PE")));
        return rows;
    }
    @Test void shortStructuresUseTwoSells(){
        var chain=chain("near");
        var straddle=FnoBasketPlan.select("strategy.STR-194",chain,BigDecimal.valueOf(100));
        var strangle=FnoBasketPlan.select("strategy.STR-195",chain,BigDecimal.valueOf(100));
        assertEquals(List.of(-1,-1),straddle.stream().map(FnoBasketPlan.Part::lots).toList());
        assertEquals(straddle.get(0).strike(),straddle.get(1).strike());
        assertNotEquals(strangle.get(0).strike(),strangle.get(1).strike());
    }
    @Test void crossExpirySelectsNearShortFarLongAtActualListedStrikes(){
        var near=chain("near");var far=chain("far");
        var calendar=FnoBasketPlan.crossExpiry("strategy.STR-199",near,far,BigDecimal.valueOf(100));
        var diagonal=FnoBasketPlan.crossExpiry("experimental.PUT_DIAGONAL",near,far,BigDecimal.valueOf(100));
        assertEquals(List.of(-1,1),calendar.stream().map(FnoBasketPlan.Part::lots).toList());
        assertEquals(calendar.get(0).strike(),calendar.get(1).strike());
        assertTrue(calendar.get(0).leg().instrumentKey().startsWith("near"));
        assertTrue(calendar.get(1).leg().instrumentKey().startsWith("far"));
        assertEquals("PE",diagonal.get(0).leg().side());
        assertNotEquals(diagonal.get(0).strike(),diagonal.get(1).strike());
    }
}
