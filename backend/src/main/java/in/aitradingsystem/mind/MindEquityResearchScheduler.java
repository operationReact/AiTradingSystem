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

/** Independent source-authorized research lifecycle. No execution service or account mode is consulted. */
@Component
@ConditionalOnProperty(name="app.mind.equity-analysis.enabled",havingValue="true",matchIfMissing=true)
public final class MindEquityResearchScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MindEquityResearchScheduler.class);
    private final MindLiveRuntime runtime;
    private final Clock clock;
    private final MarketSessionCalendar calendar;
    private final int maximum;
    private Instant startedByWorker,nextStartAttempt=Instant.MIN;
    public MindEquityResearchScheduler(MindLiveRuntime runtime,Clock clock,MarketSessionCalendar calendar,
            @Value("${app.mind.equity-analysis.maximum:1500}") int maximum){
        this.runtime=runtime;this.clock=clock;this.calendar=calendar;this.maximum=maximum;
        if(maximum<1||maximum>1500)throw new IllegalArgumentException("Invalid research roster cap");
    }
    static Set<MindLiveResearchEvaluator.Rule> rules(){
        return new IntradayDirectionalResearchScanner().definitions().stream()
            .flatMap(d->d.directions().stream().map(direction->new MindLiveResearchEvaluator.Rule(d.strategyId(),direction)))
            .collect(Collectors.toUnmodifiableSet());
    }
    @Scheduled(fixedDelayString="${app.mind.equity-analysis.poll-ms:5000}")
    public synchronized void poll(){
        try{
            Instant now=clock.instant();
            var started=runtime.researchStartedAt();
            var session=calendar.session(now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate());
            if(startedByWorker!=null&&startedByWorker.equals(started)
                &&(!startedByWorker.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()
                    .equals(now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate())
                    ||!session.tradingDay()||!now.isBefore(session.close().toInstant().plusSeconds(60)))){
                runtime.stop();startedByWorker=null;
                runtime.recordAutomaticResearchState(WAITING_FOR_SESSION);
                return;
            }
            if(started==null&&!now.isBefore(nextStartAttempt)){
                nextStartAttempt=now.plus(Duration.ofMinutes(1));
                var preflight=runtime.sourcePreflight();
                LOG.info("Equity research gate: enabled={} running={} window={} sources={}",preflight.runtimeEnabled(),preflight.running(),preflight.startWindowOpen(),preflight.sourceReadiness().sources());
                if(preflight.runtimeEnabled()&&!preflight.running()&&preflight.startWindowOpen()){
                    var status=runtime.startAvailable(rules(),maximum);
                    startedByWorker=status.startedAt();
                    LOG.info("Equity research started target={} rules={}",status.target(),rules().size());
                }else if(!preflight.runtimeEnabled()){
                    runtime.recordAutomaticResearchState(RUNTIME_DISABLED);
                }else if(!preflight.startWindowOpen()){
                    runtime.recordAutomaticResearchState(WAITING_FOR_SESSION);
                }
            }
            if(runtime.researchStartedAt()!=null)runtime.recordAutomaticResearchState(MONITORING);
        }catch(RuntimeException failure){
            runtime.recordAutomaticResearchState(WORKER_BLOCKED);
            LOG.warn("Equity research pass blocked type={} message={}",failure.getClass().getSimpleName(),failure.getMessage());
        }
    }
}
