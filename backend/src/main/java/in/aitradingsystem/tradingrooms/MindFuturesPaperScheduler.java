package in.aitradingsystem.tradingrooms;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Uses a read-only STR-176 decision as input to isolated virtual execution. */
@Component
@ConditionalOnProperty(name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},
    havingValue="true")
public class MindFuturesPaperScheduler {
    private static final Logger LOG=LoggerFactory.getLogger(MindFuturesPaperScheduler.class);
    private final MindFuturesPaperService paper;
    private final FnoFuturesResearchService research;
    private final Clock clock;
    private final boolean enabled;

    public MindFuturesPaperScheduler(MindFuturesPaperService paper,FnoFuturesResearchService research,
            Clock clock,@Value("${minttick.mind.futures-paper.enabled:true}") boolean enabled) {
        this.paper=paper;this.research=research;this.clock=clock;this.enabled=enabled;
    }

    @Scheduled(cron="0 */5 9-15 * * MON-FRI",zone="Asia/Kolkata")
    public void run() {
        if(!enabled) return;
        var rooms=paper.rooms();
        if(rooms.isEmpty()) return;
        for(var room:rooms) {
            try {paper.exit(room);} catch(RuntimeException ex) {
                LOG.warn("Futures PAPER exit deferred: {}",ex.getClass().getSimpleName());
            }
        }
        boolean upward;
        try { upward=research.evaluateAll(clock.instant()).stream()
            .anyMatch(MindFuturesPaperService::upwardCandidate); }
        catch(RuntimeException ex) {
            LOG.warn("Futures PAPER research unavailable: {}",ex.getClass().getSimpleName());
            return;
        }
        if(!upward) return;
        for(var room:rooms) {
            try {paper.enter(room);} catch(RuntimeException ex) {
                LOG.warn("Futures PAPER entry deferred: {}",ex.getClass().getSimpleName());
            }
        }
    }
}
