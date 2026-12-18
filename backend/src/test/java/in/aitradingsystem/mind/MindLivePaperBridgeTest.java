package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindLivePaperBridgeTest {
    private static BigDecimal b(String value){return new BigDecimal(value);}

    @Test void freshPriceMustBeInsideProtectionAndWithinDivergence(){
        assertTrue(MindLivePaperBridge.entryPriceValid(b("100"),b("100"),b("95"),b("110")));
        assertFalse(MindLivePaperBridge.entryPriceValid(null,b("100"),b("95"),b("110")));
        assertFalse(MindLivePaperBridge.entryPriceValid(b("95"),b("100"),b("95"),b("110")));
        assertFalse(MindLivePaperBridge.entryPriceValid(b("110"),b("100"),b("95"),b("110")));
        assertFalse(MindLivePaperBridge.entryPriceValid(b("104"),b("100"),b("95"),b("110")));
    }

    @Test void sizesWithinRiskExposureAndCashWithoutDrawdownHalt(){
        var wallet=new MindLivePaperBridge.Wallet(1_000_000,1_000_000,0);
        int qty=MindLivePaperBridge.quantity(wallet,b("100"),b("95"));
        assertTrue(qty>0);
        assertTrue(b("7.20").multiply(BigDecimal.valueOf(qty)).compareTo(b("100"))<=0);
        assertTrue(b("100").multiply(BigDecimal.valueOf(qty)).compareTo(b("2000"))<=0);
        assertEquals(0,MindLivePaperBridge.quantity(
            new MindLivePaperBridge.Wallet(1_000_000,100,0),b("100"),b("95")));
        // PAPER automation keeps trading after a losing day.
        assertTrue(MindLivePaperBridge.quantity(
            new MindLivePaperBridge.Wallet(1_000_000,1_000_000,-30_000),b("100"),b("95"))>0);
        assertEquals(0,MindLivePaperBridge.quantity(wallet,b("95"),b("95")));
    }

    @Test void exactTicksAndProtectiveExitPriorities(){
        assertEquals(0,b("100.05").compareTo(MindLivePaperBridge.aligned(b("100.05"),b("0.05"),RoundingMode.UNNECESSARY)));
        assertThrows(ArithmeticException.class,()->MindLivePaperBridge.aligned(b("100.03"),b("0.05"),RoundingMode.UNNECESSARY));
        assertEquals("STOP_LOSS",MindLivePaperBridge.exitReason(b("94"),b("95"),b("110"),true));
        assertEquals("TARGET",MindLivePaperBridge.exitReason(b("110"),b("95"),b("110"),false));
        assertEquals("SESSION_EXIT",MindLivePaperBridge.exitReason(b("100"),b("95"),b("110"),true));
        assertNull(MindLivePaperBridge.exitReason(b("100"),b("95"),b("110"),false));
    }

    @Test void priorSessionPositionRequiresCatchUpExitBeforeTodaysCloseWindow(){
        var now=java.time.Instant.parse("2026-11-13T04:00:00Z");
        var close=java.time.Instant.parse("2026-11-13T10:00:00Z");
        var prior=java.time.Instant.parse("2026-11-12T04:00:00Z");
        var today=now.minusSeconds(60);
        assertTrue(MindLivePaperBridge.sessionExitRequired(now,prior,close));
        assertFalse(MindLivePaperBridge.sessionExitRequired(now,today,close));
        assertTrue(MindLivePaperBridge.sessionExitRequired(close.minusSeconds(900),today,close));
        assertEquals("SESSION_EXIT",MindLivePaperBridge.exitReason(b("100"),b("95"),b("110"),
                MindLivePaperBridge.sessionExitRequired(now,prior,close)));
        assertEquals("STOP_LOSS",MindLivePaperBridge.exitReason(b("94"),b("95"),b("110"),true));
    }

    @Test void recoveryFailureBlocksEntriesButDoesNotSkipProtectiveExits(){
        var bridge=mock(MindLivePaperBridge.class);
        UUID held=UUID.randomUUID();
        when(bridge.configured()).thenReturn(true);
        when(bridge.openTrades()).thenReturn(List.of(held));
        when(bridge.exit(held)).thenReturn(new MindLivePaperBridge.Outcome("HOLD",held,null));
        when(bridge.recoverExpiredReservations()).thenThrow(new IllegalStateException("ledger unavailable"));
        new MindLivePaperBridgeScheduler(bridge).poll();
        var order=inOrder(bridge);
        order.verify(bridge).exit(held);
        order.verify(bridge).recoverExpiredReservations();
        verify(bridge,never()).candidates();
        verify(bridge,never()).enter(any());
    }

    @Test void schedulerProcessesExitsBeforeEntriesAndSuppressesEntriesWhenExitUnhealthy(){
        var bridge=mock(MindLivePaperBridge.class);
        UUID held=UUID.randomUUID(), candidate=UUID.randomUUID();
        when(bridge.configured()).thenReturn(true);
        when(bridge.openTrades()).thenReturn(List.of(held));
        when(bridge.candidates()).thenReturn(List.of(candidate));
        when(bridge.exit(held)).thenReturn(new MindLivePaperBridge.Outcome("FRESH_QUOTE_UNAVAILABLE",held,null));
        var scheduler=new MindLivePaperBridgeScheduler(bridge);
        scheduler.poll();
        verify(bridge,never()).candidates();
        verify(bridge,never()).enter(any());
        when(bridge.exit(held)).thenReturn(new MindLivePaperBridge.Outcome("HOLD",held,null));
        when(bridge.enter(candidate)).thenReturn(new MindLivePaperBridge.Outcome("EXACT_PAPER_CONTRACT_NOT_CERTIFIED",candidate,null));
        scheduler.poll();
        var ordered=inOrder(bridge);
        ordered.verify(bridge,times(2)).exit(held);
        ordered.verify(bridge).candidates();
        ordered.verify(bridge).enter(candidate);
    }
}
