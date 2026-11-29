package in.aitradingsystem.tradingrooms;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Owner-bound, read-only broker reconciliation. This component deliberately
 * has no dependency on the submission coordinator and never places, cancels
 * or modifies an order. It remains useful after the dispatch gate is closed.
 */
@Component
@ConditionalOnProperty(prefix="minttick.live-equity.reconciliation",name="enabled",havingValue="true")
public class LiveEquityReconciliationScheduler {
    private static final Logger log=LoggerFactory.getLogger(LiveEquityReconciliationScheduler.class);
    private final CustomerLiveEquityOrderService orders;
    private final LiveEquityReconciliationCoordinator reconciliation;
    private final Clock clock;
    private final String ownerSubject;

    public LiveEquityReconciliationScheduler(CustomerLiveEquityOrderService orders,
            LiveEquityReconciliationCoordinator reconciliation, Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.orders=orders;
        this.reconciliation=reconciliation;
        this.clock=clock;
        this.ownerSubject=ownerSubject;
    }

    @Scheduled(fixedDelayString="${minttick.live-equity.reconciliation.poll-ms:60000}")
    public synchronized void run() {
        if (ownerSubject==null || ownerSubject.isBlank()) return;
        try {
            var pending=orders.pendingOwnerReconciliations(ownerSubject,clock.instant().minus(Duration.ofSeconds(60)));
            int checked=0, failed=0;
            for (var task:pending) {
                try {
                    reconciliation.reconcile(task.owner(),task.roomId(),task.orderId());
                    checked++;
                } catch (RuntimeException unavailable) {
                    failed++;
                }
            }
            if (!pending.isEmpty()) log.info("LIVE reconciliation checked={} failed={}",checked,failed);
        } catch (RuntimeException unavailable) {
            log.warn("LIVE reconciliation work list unavailable");
        }
    }
}
