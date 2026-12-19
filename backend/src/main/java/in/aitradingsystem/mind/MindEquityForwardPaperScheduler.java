package in.aitradingsystem.mind;

import in.aitradingsystem.scanner.MindLiveRuntime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Compatibility execution-side consumer of research observations.
 * Cannot start, stop, or change the research runtime. */
@Component
@ConditionalOnProperty(name="app.mind.equity-forward-paper.enabled",havingValue="true")
public final class MindEquityForwardPaperScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MindEquityForwardPaperScheduler.class);
    private final MindLiveRuntime runtime;
    private final MindEquityForwardPaperService simulation;
    private final String subject;
    public MindEquityForwardPaperScheduler(MindLiveRuntime runtime,MindEquityForwardPaperService simulation,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String subject) {
        this.runtime=runtime;this.simulation=simulation;this.subject=subject;
    }
    @Scheduled(fixedDelayString="${app.mind.equity-forward-paper.poll-ms:5000}")
    public void poll() {
        try {
            if(runtime.researchStartedAt()!=null&&simulation.owner(subject).isPresent()&&simulation.paperMode())
                simulation.poll(subject);
        }catch(RuntimeException failure){
            LOG.warn("Forward result consumer blocked type={}",failure.getClass().getSimpleName());
        }
    }
}
