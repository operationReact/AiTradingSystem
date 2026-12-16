package in.aitradingsystem.mind;

import in.aitradingsystem.tradingrooms.CustomerPaperWalletService;
import in.aitradingsystem.tradingrooms.CustomerPaperWalletService.PaperWallet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static in.aitradingsystem.mind.MindPaperCapitalSnapshotService.Blocker.*;

class MindPaperCapitalSnapshotServiceTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private final UUID owner=UUID.randomUUID(),room=UUID.randomUUID();
    private final CustomerPaperWalletService wallets=mock(CustomerPaperWalletService.class);
    private final MindPaperCapitalSnapshotService service=new MindPaperCapitalSnapshotService(
            wallets,Clock.fixed(NOW,ZoneOffset.UTC));
    private PaperWallet wallet(UUID id,String mode,boolean halted,long cash,Instant updated){
        return new PaperWallet(id,mode,"PAPER_FUNDED",100000L,cash,15000L,-4000L,
                halted,8L,updated,!halted);
    }
    @Test void readsExactScopeAndLedgerWithoutDoubleSubtractingReservations(){
        var updated=NOW.minusSeconds(3600);
        when(wallets.get(owner,room)).thenReturn(wallet(room,"PAPER",false,50000,updated));
        var result=service.observe(owner,room);
        assertEquals(owner.toString(),result.scope().ownerSubject());
        assertEquals(room.toString(),result.scope().accountId());
        assertEquals(MindResearchSelection.Mode.PAPER,result.scope().mode());
        assertEquals(50000L,result.availableCashPaise());
        assertEquals(15000L,result.reservedCashPaise());
        assertEquals(-4000L,result.realizedPnlPaise());
        assertEquals(8L,result.ledgerVersion());
        assertEquals(NOW,result.observedAt());
        assertEquals(updated,result.ledgerUpdatedAt());
        assertTrue(result.blockers().isEmpty());
        assertFalse(result.canAuthorizeCapital());
        assertFalse(result.orderDispatchAuthorized());
        verify(wallets).get(owner,room);
        verifyNoMoreInteractions(wallets);
    }
    @Test void pausedEmptyOrInvalidWalletNeverBecomesAuthority(){
        when(wallets.get(owner,room)).thenReturn(wallet(room,"PAPER",true,0,NOW.plusSeconds(1)));
        var result=service.observe(owner,room);
        assertEquals(List.of(WALLET_PAUSED,NO_AVAILABLE_CASH,INVALID_LEDGER_OBSERVATION),result.blockers());
        assertFalse(result.orderDispatchAuthorized());
    }
    @Test void rejectsWrongRoomOrModeAndPropagatesOwnershipFailure(){
        when(wallets.get(owner,room)).thenReturn(wallet(UUID.randomUUID(),"PAPER",false,100,NOW),
                wallet(room,"LIVE",false,100,NOW));
        assertThrows(IllegalStateException.class,()->service.observe(owner,room));
        assertThrows(IllegalStateException.class,()->service.observe(owner,room));
        var other=UUID.randomUUID();
        when(wallets.get(other,room)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        assertThrows(ResponseStatusException.class,()->service.observe(other,room));
        assertThrows(NullPointerException.class,()->service.observe(null,room));
    }
}
