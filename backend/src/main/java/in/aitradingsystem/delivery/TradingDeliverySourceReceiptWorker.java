package in.aitradingsystem.delivery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** No provider calls, external secrets, or trading mutations. */
@Component
public class TradingDeliverySourceReceiptWorker {
    private static final Logger LOG=LoggerFactory.getLogger(TradingDeliverySourceReceiptWorker.class);
    private final TradingDeliverySourceReceiptService sources;
    private final String revision;
    public TradingDeliverySourceReceiptWorker(TradingDeliverySourceReceiptService sources,
            @Value("${APP_BUILD_REVISION:}") String revision) {
        this.sources=sources;
        this.revision=revision;
    }

    @Scheduled(initialDelay=20000,fixedDelay=120000)
    public void capture() {
        if(!revision.matches("[0-9a-f]{40}")) return;
        try { sources.capture(revision); }
        catch(RuntimeException unavailable) { LOG.warn("Delivery source receipt capture unavailable"); }
    }
}
