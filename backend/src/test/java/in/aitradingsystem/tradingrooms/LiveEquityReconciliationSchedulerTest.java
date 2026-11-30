package in.aitradingsystem.tradingrooms;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class LiveEquityReconciliationSchedulerTest {
    private final CustomerLiveEquityOrderService orders=mock(CustomerLiveEquityOrderService.class);
    private final LiveEquityReconciliationCoordinator reconciliation=mock(LiveEquityReconciliationCoordinator.class);
    private final Instant now=Instant.parse("2026-11-29T14:00:00Z");
    private final Clock clock=Clock.fixed(now,ZoneOffset.UTC);

    @Test void blankOwnerNeverReadsBrokerOrLedger() {
        new LiveEquityReconciliationScheduler(orders,reconciliation,clock," ").run();
        verifyNoInteractions(orders,reconciliation);
    }

    @Test void readsOnlyEligibleOwnerTasksAndContinuesAfterAFailure() {
        var owner=UUID.randomUUID();
        var room=UUID.randomUUID();
        var first=new CustomerLiveEquityOrderService.ReconciliationTask(owner,room,UUID.randomUUID());
        var second=new CustomerLiveEquityOrderService.ReconciliationTask(owner,room,UUID.randomUUID());
        when(orders.pendingOwnerReconciliations("owner-sub",now.minusSeconds(60)))
            .thenReturn(List.of(first,second));
        when(reconciliation.reconcile(owner,room,first.orderId())).thenThrow(new IllegalStateException());
        new LiveEquityReconciliationScheduler(orders,reconciliation,clock,"owner-sub").run();
        verify(reconciliation).reconcile(owner,room,first.orderId());
        verify(reconciliation).reconcile(owner,room,second.orderId());
        verifyNoMoreInteractions(reconciliation);
    }
}
