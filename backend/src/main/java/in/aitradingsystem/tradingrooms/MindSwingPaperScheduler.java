package in.aitradingsystem.tradingrooms;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Swing and Positional PAPER only. Each order remains subject to server gates. */
@Component
public class MindSwingPaperScheduler {
    private static final Logger LOG=LoggerFactory.getLogger(MindSwingPaperScheduler.class);
    private final MindSwingPaperService service;
    private final boolean enabled;

    public MindSwingPaperScheduler(MindSwingPaperService service,
            @Value("${minttick.mind.swing-paper.enabled:true}") boolean enabled) {
        this.service=service; this.enabled=enabled;
    }

    @Scheduled(cron="0 */1 9-15 * * MON-FRI",zone="Asia/Kolkata")
    public void run() {
        if(!enabled) return;
        for(var room:service.rooms()) {
            for(UUID trade:service.openTrades(room.owner(),room.id())) {
                try { service.exit(room.owner(),room.id(),trade); }
                catch(RuntimeException ex) { LOG.warn("Daily equity PAPER exit deferred: {}",ex.getClass().getSimpleName()); }
            }
            for(Long candidate:service.candidates()) {
                try { service.enter(room.owner(),room.id(),candidate); }
                catch(RuntimeException ex) { LOG.warn("Daily equity PAPER entry deferred: {}",ex.getClass().getSimpleName()); }
            }
        }
    }
}
