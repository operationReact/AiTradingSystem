package in.aitradingsystem.delivery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** No broker requests, no order permission and no external data acquisition. */
@Component
public class TradingDeliveryObservationWorker {
    private static final Logger LOG=LoggerFactory.getLogger(TradingDeliveryObservationWorker.class);
    private final TradingDeliveryObservationService observations;
    private final String ownerSubject;
    public TradingDeliveryObservationWorker(TradingDeliveryObservationService observations,
        @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.observations=observations;this.ownerSubject=ownerSubject;
    }
    @Scheduled(initialDelay=15000,fixedDelay=60000)
    public void capture() {
        if(ownerSubject.isBlank()) return;
        try { observations.capture(ownerSubject); }
        catch(RuntimeException unavailable) { LOG.warn("Trading delivery observation refresh unavailable"); }
    }
}
