package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionLifecycleModelsTest {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");

    @Test void fullDisplayedDepthFillsAtTheTouch(){
        var f=MindOptionFillModel.fill(new BigDecimal("100.00"),650L,65,false,null);
        assertEquals(0,f.price().compareTo(new BigDecimal("100.00")));assertEquals(0,f.shortfall());
    }

    @Test void shortfallWalksASyntheticBookAgainstTheTrader(){
        // Sell 130 with 65 displayed: 65 at 100.00, 65 at 99.95, average 99.975 floored to 99.95.
        var sell=MindOptionFillModel.fill(new BigDecimal("100.00"),65L,130,false,new BigDecimal("0.05"));
        assertEquals(0,sell.price().compareTo(new BigDecimal("99.95")));assertEquals(65,sell.shortfall());
        // Buy 195 with 65 displayed: 100.00, 100.05, 100.10, average 100.05.
        var buy=MindOptionFillModel.fill(new BigDecimal("100.00"),65L,195,true,new BigDecimal("0.05"));
        assertEquals(0,buy.price().compareTo(new BigDecimal("100.05")));assertEquals(130,buy.shortfall());
        // Unknown depth: one tick worse for everything.
        var unknown=MindOptionFillModel.fill(new BigDecimal("100.00"),null,65,true,null);
        assertEquals(0,unknown.price().compareTo(new BigDecimal("100.05")));assertEquals(65,unknown.shortfall());
        // A sale is never priced below one tick.
        assertEquals(0,MindOptionFillModel.fill(new BigDecimal("0.05"),null,65,false,null).price().compareTo(new BigDecimal("0.05")));
        assertThrows(IllegalArgumentException.class,()->MindOptionFillModel.fill(BigDecimal.ZERO,1L,1,true,null));
    }

    @Test void rollsOnlySingleExpirySwingCashBasketsOnExpiryDayWindow(){
        var expiry=LocalDate.of(2026,12,22);
        var at=ZonedDateTime.of(expiry,LocalTime.of(14,45),IST);
        assertTrue(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",false,false,expiry,at));
        assertFalse(MindOptionRolling.shouldRoll("INTRADAY","strategy.STR-196",false,false,expiry,at));
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-199",false,false,expiry,at),"cross-expiry");
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",true,false,expiry,at),"physical");
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",false,true,expiry,at),"never chained");
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",false,false,expiry,at.withHour(14).withMinute(30)));
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",false,false,expiry,at.withMinute(55)));
        assertFalse(MindOptionRolling.shouldRoll("SWING","strategy.STR-196",false,false,expiry.plusDays(7),at));
        assertEquals(ZonedDateTime.of(expiry,LocalTime.of(14,55),IST).toInstant(),MindOptionRolling.intentExpiry(at));
    }

    @Test void eventWindowBlocksShortPremiumUntilExpiryOnly(){
        var today=LocalDate.of(2026,12,18);var expiry=LocalDate.of(2026,12,22);
        var market=new MindOptionEventGate.Event(UUID.randomUUID(),null,LocalDate.of(2026,12,19),null,"RBI_POLICY","RBI MPC","https://rbi.org.in/x");
        var stock=new MindOptionEventGate.Event(UUID.randomUUID(),"NSE_EQ|INE002A01018",LocalDate.of(2026,12,20),null,"EARNINGS","Q3","https://nseindia.com/x");
        var later=new MindOptionEventGate.Event(UUID.randomUUID(),null,LocalDate.of(2026,12,30),null,"FOMC","FOMC","https://federalreserve.gov/x");
        assertSame(market,MindOptionEventGate.blocking("strategy.STR-195","NSE_INDEX|Nifty 50",today,expiry,List.of(later,market)));
        assertNull(MindOptionEventGate.blocking("strategy.STR-192","NSE_INDEX|Nifty 50",today,expiry,List.of(market)),"long premium allowed");
        assertNull(MindOptionEventGate.blocking("strategy.STR-196","NSE_INDEX|Nifty 50",today,expiry,List.of(stock,later)));
        assertSame(stock,MindOptionEventGate.blocking("strategy.STR-196","NSE_EQ|INE002A01018",today,expiry,List.of(stock)));
        assertNull(MindOptionEventGate.blocking("strategy.STR-196","NSE_INDEX|Nifty 50",today,expiry,List.of()));
    }

    @Test void operatorEventsNeedAnHttpsSourceAndAKnownKind(){
        var now=Instant.parse("2026-12-18T06:00:00Z");
        var ok=new MindOptionEventController.Input(LocalDate.of(2026,12,19),null,"RBI_POLICY",null,"RBI MPC decision","https://www.rbi.org.in/Scripts/x.aspx");
        assertTrue(MindOptionEventController.valid(ok,now));
        assertFalse(MindOptionEventController.valid(new MindOptionEventController.Input(ok.eventDate(),null,"RUMOUR",null,ok.title(),ok.sourceUrl()),now));
        assertFalse(MindOptionEventController.valid(new MindOptionEventController.Input(ok.eventDate(),null,ok.kind(),null,ok.title(),"http://x.in"),now));
        assertFalse(MindOptionEventController.valid(new MindOptionEventController.Input(ok.eventDate(),null,ok.kind(),"bad|key",ok.title(),ok.sourceUrl()),now));
        assertFalse(MindOptionEventController.valid(new MindOptionEventController.Input(ok.eventDate(),Instant.parse("2026-12-21T05:00:00Z"),ok.kind(),null,ok.title(),ok.sourceUrl()),now),
            "start time must be on the event date");
    }

    @Test void openBasketIsMarkedToWhatClosingNowWouldRealise(){
        var legs=List.of(
            new MindOptionOpenMarks.LegMark("a","CE",BigDecimal.valueOf(24000),65,BigDecimal.valueOf(100),BigDecimal.valueOf(120),BigDecimal.valueOf(121)),
            new MindOptionOpenMarks.LegMark("b","CE",BigDecimal.valueOf(24100),-65,BigDecimal.valueOf(60),BigDecimal.valueOf(70),BigDecimal.valueOf(71)));
        // Entry: buy 100, sell 60 => -2600 rupees before fees. Close now: sell at 120 (+7800), buy at 71 (-4615).
        var m=MindOptionOpenMarks.mark(-260_000-7,legs);
        assertEquals("MARKED_TO_EXECUTABLE_QUOTES",m.status());
        long closeFees=6_426; // two Rs 20 orders, Rs 11.70 STT, exchange charge, stamp duty and GST
        assertEquals(780_000-461_500-closeFees,m.closeValuePaise());
        assertEquals(-260_007+780_000-461_500-closeFees,m.unrealizedPaise());
        var missing=MindOptionOpenMarks.mark(0,List.of(new MindOptionOpenMarks.LegMark("a","CE",BigDecimal.TEN,65,BigDecimal.ONE,null,null)));
        assertEquals("QUOTE_UNAVAILABLE",missing.status());assertNull(missing.unrealizedPaise());
    }

    @Test void stockBasketsReserveUncoveredPutDeliveryValue(){
        var shortPut=new FnoBasketPayoff.Leg("p1","PE",BigDecimal.valueOf(1500),-500,BigDecimal.TEN,BigDecimal.valueOf(11));
        var longPut=new FnoBasketPayoff.Leg("p2","PE",BigDecimal.valueOf(1400),500,BigDecimal.ONE,BigDecimal.valueOf(2));
        var call=new FnoBasketPayoff.Leg("c1","CE",BigDecimal.valueOf(1600),500,BigDecimal.ONE,BigDecimal.valueOf(2));
        // Uncovered put notional (1500-1400) x 500 = Rs 50,000; half reserved = Rs 25,000.
        assertEquals(2_500_000,MindOptionPhysicalSettlement.deliveryReserve(List.of(shortPut,longPut)));
        assertEquals(37_500_000,MindOptionPhysicalSettlement.deliveryReserve(List.of(shortPut,call)));
        assertEquals(0,MindOptionPhysicalSettlement.deliveryReserve(List.of(longPut,call)));
    }
    @org.junit.jupiter.api.Test
    void forwardRollRequiresANewLaterExactPlanBeforeDeadline(){
        var old=java.time.LocalDate.of(2026,12,22);
        var created=java.time.Instant.parse("2026-12-22T09:10:00Z");
        var expires=created.plusSeconds(900);
        var now=created.plusSeconds(60);
        var later=java.util.List.of(old.plusDays(7));
        org.junit.jupiter.api.Assertions.assertTrue(MindOptionRolling.forwardCandidate(old,created,expires,now,now,later));
        org.junit.jupiter.api.Assertions.assertFalse(MindOptionRolling.forwardCandidate(old,created,expires,created.minusSeconds(1),now,later));
        org.junit.jupiter.api.Assertions.assertFalse(MindOptionRolling.forwardCandidate(old,created,expires,now,expires,later));
        org.junit.jupiter.api.Assertions.assertFalse(MindOptionRolling.forwardCandidate(old,created,expires,now,now,java.util.List.of(old)));
        org.junit.jupiter.api.Assertions.assertFalse(MindOptionRolling.forwardCandidate(old,created,expires,now,now,java.util.List.of(old.plusDays(7),old.plusDays(14))));
    }

}
