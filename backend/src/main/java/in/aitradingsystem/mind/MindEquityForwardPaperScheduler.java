package in.aitradingsystem.mind;

import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.scanner.MindLiveResearchEvaluator;
import in.aitradingsystem.scanner.MindLiveRuntime;
import static in.aitradingsystem.scanner.MindLiveRuntime.AutomaticResearchState.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Explicit experimental opt-in. Starts only the existing research runtime, never a broker order. */
@Component
@ConditionalOnProperty(name="app.mind.equity-forward-paper.enabled",havingValue="true")
public final class MindEquityForwardPaperScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MindEquityForwardPaperScheduler.class);
    private final MindLiveRuntime runtime;
    private final MindEquityForwardPaperService simulation;
    private final Clock clock;
    private final MarketSessionCalendar calendar;
    private final String subject;
    private final int maximum;
    private Instant startedByWorker,nextStartAttempt=Instant.MIN;
    public MindEquityForwardPaperScheduler(MindLiveRuntime runtime,MindEquityForwardPaperService simulation,
            Clock clock,MarketSessionCalendar calendar,@Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String subject,
            @Value("${app.mind.equity-forward-paper.maximum:1500}") int maximum){
        this.runtime=runtime;this.simulation=simulation;this.clock=clock;this.calendar=calendar;this.subject=subject;this.maximum=maximum;
        if(maximum<1||maximum>1500)throw new IllegalArgumentException("Invalid forward research roster cap");
    }
    static Set<MindLiveResearchEvaluator.Rule> rules(){
        return new IntradayDirectionalResearchScanner().definitions().stream()
            .flatMap(d->d.directions().stream().map(direction->new MindLiveResearchEvaluator.Rule(d.strategyId(),direction)))
            .collect(Collectors.toUnmodifiableSet());
    }
    @Scheduled(fixedDelayString="${app.mind.equity-forward-paper.poll-ms:5000}")
    public synchronized void poll(){
        try{
            Instant now=clock.instant();
            var quotes=runtime.forwardQuotes();
            boolean allowed=simulation.owner(subject).isPresent()&&simulation.paperMode();
            var session=calendar.session(now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate());
            if(startedByWorker!=null&&startedByWorker.equals(quotes.startedAt())
                &&(!allowed||!startedByWorker.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()
                    .equals(now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate())
                    ||!session.tradingDay()||!now.isBefore(session.close().toInstant().plusSeconds(60)))){
                runtime.stop();startedByWorker=null;
                runtime.recordAutomaticResearchState(allowed?WAITING_FOR_SESSION:OWNER_OR_MODE_BLOCKED);
                return;
            }
            if(!allowed){runtime.recordAutomaticResearchState(OWNER_OR_MODE_BLOCKED);
                LOG.info("Equity forward PAPER gate: owner/paper not allowed");return;}
            if(quotes.startedAt()==null&&!now.isBefore(nextStartAttempt)){
                nextStartAttempt=now.plus(Duration.ofMinutes(1));
                var preflight=runtime.sourcePreflight();
                LOG.info("Equity forward PAPER gate: enabled={} running={} window={} sources={}",preflight.runtimeEnabled(),preflight.running(),preflight.startWindowOpen(),preflight.sourceReadiness().sources());
                if(preflight.runtimeEnabled()&&!preflight.running()&&preflight.startWindowOpen()){
                    var status=runtime.startAvailable(rules(),maximum);
                    startedByWorker=status.startedAt();
                    LOG.info("Experimental equity forward PAPER research started target={} rules={}",status.target(),rules().size());
                }else if(!preflight.runtimeEnabled()){
                    runtime.recordAutomaticResearchState(RUNTIME_DISABLED);
                }else if(!preflight.startWindowOpen()){
                    runtime.recordAutomaticResearchState(WAITING_FOR_SESSION);
                }
            }
            if(runtime.forwardQuotes().startedAt()!=null){
                var result=simulation.poll(subject);
                runtime.recordAutomaticResearchState(MONITORING);
                if(result.entries()>0||result.exits()>0)
                    LOG.info("Experimental equity forward PAPER entries={} exits={} open={}",result.entries(),result.exits(),result.open());
            }
        }catch(RuntimeException failure){
            runtime.recordAutomaticResearchState(WORKER_BLOCKED);
            LOG.warn("Experimental equity forward PAPER pass blocked type={} message={}",failure.getClass().getSimpleName(),failure.getMessage());
        }
    }
}
