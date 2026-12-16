package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.mind.MindPaperCapitalSnapshotService;
import in.aitradingsystem.mind.MindResearchSelection;
import in.aitradingsystem.risk.PositionSizeRequest;
import in.aitradingsystem.risk.TradingStyle;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindPaperEntryCapitalServiceTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private final UUID owner=UUID.randomUUID(),room=UUID.randomUUID(),signal=UUID.randomUUID();
    private final MindPaperAllocationPreviewService allocation=mock(MindPaperAllocationPreviewService.class);
    private final MindPaperCashReservationService reservations=mock(MindPaperCashReservationService.class);
    private final CustomerPaperOrderService orders=mock(CustomerPaperOrderService.class);
    private final MindOwnerCapitalRiskService ownerRisk=mock(MindOwnerCapitalRiskService.class);
    private final MindPaperEntryCapitalService service=new MindPaperEntryCapitalService(
            allocation,reservations,orders,Clock.fixed(NOW,ZoneOffset.UTC),ownerRisk);
    private final PositionSizeRequest setup=new PositionSizeRequest(42,"NSE","TEST-EQ",
            new BigDecimal("100"),new BigDecimal("95"),new BigDecimal("110"),"STR-001",TradingStyle.INTRADAY);
    private MindPaperAllocationPreviewService.Preview plan(UUID accountOwner,List<String> blockers){
        var scope=new MindResearchSelection.Scope(accountOwner.toString(),room.toString(),MindResearchSelection.Mode.PAPER);
        var wallet=new MindPaperCapitalSnapshotService.Snapshot(scope,NOW,NOW,4,100000,100000,0,0,List.of());
        var account=new MindPaperAllocationPreviewService.Account(wallet,NOW,List.of(),blockers);
        return new MindPaperAllocationPreviewService.Preview(account,1,
                List.of(new MindPaperAllocationPreviewService.Allocation(42,5,50100,"PLANNED_ONLY")),49900);
    }
    @Test void usesFeeInclusiveHoldAndSmallerLotAlignedQuantityBeforeReservedFill(){
        when(allocation.preview(owner,room,List.of(setup))).thenReturn(plan(owner,List.of()));
        var hold=new MindPaperCashReservationService.Hold(signal,42,20100,4,NOW,NOW.plusSeconds(60),null,null);
        when(reservations.reserve(owner,room,signal,42,20100,4,NOW.plusSeconds(60))).thenReturn(hold);
        when(ownerRisk.entryAllowed(owner,room,42,20100,1)).thenReturn(true);
        var receipt=mock(CustomerPaperOrderService.Receipt.class);
        when(orders.submitReservedBuy(owner,room,signal,42,2,setup.entryPrice())).thenReturn(receipt);
        assertSame(receipt,service.reserveAndFill(owner,room,signal,setup,3,2,NOW.plusSeconds(90)).orElseThrow());
        var order=inOrder(allocation,reservations,orders);
        order.verify(allocation).preview(owner,room,List.of(setup));
        order.verify(reservations).reserve(owner,room,signal,42,20100,4,NOW.plusSeconds(60));
        order.verify(orders).submitReservedBuy(owner,room,signal,42,2,setup.entryPrice());
        verifyNoMoreInteractions(orders);
    }
    @Test void blocksMismatchedScopeOrRiskRejectionBeforeCapitalMutation(){
        when(allocation.preview(owner,room,List.of(setup))).thenReturn(plan(UUID.randomUUID(),List.of()),
                plan(owner,List.of("DAILY_REALIZED_LOSS_LIMIT")));
        assertTrue(service.reserveAndFill(owner,room,signal,setup,3,1,NOW.plusSeconds(90)).isEmpty());
        assertTrue(service.reserveAndFill(owner,room,signal,setup,3,1,NOW.plusSeconds(90)).isEmpty());
        assertTrue(service.reserveAndFill(owner,room,signal,setup,3,1,NOW).isEmpty());
        verifyNoInteractions(reservations,orders);
    }
    @Test void unapprovedOwnerPolicyBlocksBeforeCashMutation(){
        when(allocation.preview(owner,room,List.of(setup))).thenReturn(plan(owner,List.of()));
        assertTrue(service.reserveAndFill(owner,room,signal,setup,2,1,NOW.plusSeconds(60)).isEmpty());
        verify(ownerRisk).entryAllowed(owner,room,42,20100,1);
        verifyNoInteractions(reservations,orders);
    }
    @Test void fillFailurePropagatesAndNeverFallsBackToUnreservedOrder(){
        when(allocation.preview(owner,room,List.of(setup))).thenReturn(plan(owner,List.of()));
        var hold=new MindPaperCashReservationService.Hold(signal,42,20100,4,NOW,NOW.plusSeconds(30),null,null);
        when(reservations.reserve(owner,room,signal,42,20100,4,NOW.plusSeconds(30))).thenReturn(hold);
        when(ownerRisk.entryAllowed(owner,room,42,20100,1)).thenReturn(true);
        when(orders.submitReservedBuy(owner,room,signal,42,2,setup.entryPrice()))
                .thenThrow(new IllegalStateException("stale quote"));
        assertThrows(IllegalStateException.class,()->service.reserveAndFill(owner,room,signal,setup,2,1,NOW.plusSeconds(30)));
        verify(orders).submitReservedBuy(owner,room,signal,42,2,setup.entryPrice());
        verifyNoMoreInteractions(orders);
    }
}
