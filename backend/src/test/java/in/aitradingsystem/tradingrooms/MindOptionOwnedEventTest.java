package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindOptionOwnedEventTest {
    private static BigDecimal n(int n){return BigDecimal.valueOf(n);}
    private static CustomerPaperFnoMarketController.Leg leg(String key,String side){
        return new CustomerPaperFnoMarketController.Leg(key,key,side,65,new BigDecimal("0.05"),n(10),n(11),
            null,null,true,true,null,null,null,null,null,null,null,null);
    }
    private static List<CustomerPaperFnoMarketController.Strike> chain(){
        var rows=new ArrayList<CustomerPaperFnoMarketController.Strike>();
        for(int strike=80;strike<=120;strike+=10)rows.add(new CustomerPaperFnoMarketController.Strike(
            n(strike),leg(strike+"CE","CE"),leg(strike+"PE","PE")));
        return rows;
    }
    @Test void ownedOverlayRequiresExactStockLotAndPositionalRegime(){
        for(var id:List.of("strategy.STR-187","strategy.STR-188","strategy.STR-189")){
            var parts=FnoBasketPlan.select(id,chain(),n(100));
            assertTrue(MindOptionOwnedEquity.shape(id,parts,n(100)));
            assertFalse(MindOptionOwnedEquity.eligible(id,false,true,"RANGE"));
            assertFalse(MindOptionOwnedEquity.eligible(id,true,false,"RANGE"));
        }
        assertFalse(MindOptionOwnedEquity.shape("strategy.STR-188",FnoBasketPlan.select("strategy.STR-188",chain(),n(100)),n(120)));
        assertEquals(55000,MindOptionOwnedEquity.combined(n(100),n(110),65,-10000));
        var calls=List.of(new FnoBasketPayoff.Leg("call","CE",n(110),-65,n(10),n(11)));
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(calls));
        assertThrows(IllegalArgumentException.class,()->MindOptionOwnedEquity.shortCallStress(calls,n(100),64));
        assertTrue(MindOptionOwnedEquity.shortCallStress(calls,n(120),65)>0);
    }
    @Test void eventHypothesisNeedsFutureAttestedScheduleAndFreshHighIv(){
        Instant now=Instant.parse("2026-12-21T05:00:00Z"),start=now.plus(Duration.ofHours(24));
        var date=LocalDate.of(2026,12,22);var expiry=date.plusDays(2);
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideFnoSession(start)).thenReturn(true);
        when(calendar.isTradingDay(date.plusDays(1))).thenReturn(true);
        var event=new MindOptionEventGate.Event(UUID.randomUUID(),null,date,start,"RBI_POLICY","Policy","https://www.rbi.org.in/event");
        var ctx=new FnoIvRankResearchService.IvContext(now.minusSeconds(10),n(18),n(80),n(80),200,"SOURCE_ALIGNED");
        String key=FnoLongOptionCrossoverV1.UNDERLYING;
        assertEquals(event,MindOptionEventForward.select(key,false,expiry,now,ctx,List.of(event),calendar));
        assertNull(MindOptionEventForward.select(key,true,expiry,now,ctx,List.of(event),calendar));
        assertNull(MindOptionEventForward.select(key,false,expiry,start.plusSeconds(1),ctx,List.of(event),calendar));
        assertNull(MindOptionEventForward.select(key,false,expiry,now,null,List.of(event),calendar));
        var other=new MindOptionEventGate.Event(UUID.randomUUID(),null,date,start,"CPI_INDIA","CPI","https://www.pib.gov.in/event");
        assertNull(MindOptionEventForward.select(key,false,expiry,now,ctx,List.of(event,other),calendar));
        assertTrue(MindOptionEventForward.shape(FnoBasketPlan.select(MindOptionEventForward.ID,chain(),n(100)),n(100)));
        var plan=MindOptionForwardPlan.parse(MindOptionEventForward.attach("{\"anchor\":100}",event,ctx));
        assertTrue(MindOptionEventForward.same(plan,event));
        assertFalse(MindOptionEventForward.same(plan,other));
        assertNotEquals(MindOptionExitPolicy.LEGACY,MindOptionExitPolicy.choose(MindOptionEventForward.ID));
    }
}
