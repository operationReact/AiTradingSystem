package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.mind.MindEngineObservationStore;
import in.aitradingsystem.mind.MindEngineObservationStore.Observation;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="app.mind.futures-analysis.enabled",havingValue="true",matchIfMissing=true)
public class MindFuturesAnalysisScheduler {
    private static final Set<String> INTRADAY=Set.of("strategy.STR-170","strategy.STR-175","strategy.STR-179");
    private final FnoFuturesResearchService research;
    private final MindEngineObservationStore store;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    public MindFuturesAnalysisScheduler(FnoFuturesResearchService research,MindEngineObservationStore store,MarketSessionCalendar calendar,Clock clock){
        this.research=research;this.store=store;this.calendar=calendar;this.clock=clock;
    }
    @Scheduled(fixedDelayString="${app.mind.futures-analysis.interval-ms:300000}",initialDelayString="${app.mind.futures-analysis.initial-delay-ms:90000}")
    public void analyze(){
        Instant now=clock.instant();
        if(!calendar.isInsideFnoSession(now))return;
        Instant cycle=now.truncatedTo(ChronoUnit.MINUTES);
        try{store.append(research.evaluateIndependent(now).stream().map(r->observation(r,cycle)).toList());}
        catch(RuntimeException ex){store.append(List.of(new Observation("FUTURES_INTRADAY",cycle,now,"Futures universe","ENGINE_STATUS","BLOCKED","NONE",
            "FUTURES_RESEARCH_SOURCE_UNAVAILABLE",null,null,"futures-analysis-v1"),new Observation("FUTURES_POSITIONAL",cycle,now,"Futures universe","ENGINE_STATUS","BLOCKED","NONE","FUTURES_RESEARCH_SOURCE_UNAVAILABLE",null,null,"futures-analysis-v1")));}
    }
    static Observation observation(FnoFuturesResearchService.StrategyStatus r,Instant cycle){
        String engine=INTRADAY.contains(r.strategyId())?"FUTURES_INTRADAY":"FUTURES_POSITIONAL";
        String status="RESEARCH_CANDIDATE".equals(r.status())?"RESEARCH_CANDIDATE":
            r.status().startsWith("BLOCKED")?"BLOCKED":"NO_TRADE";
        return new Observation(engine,cycle,r.evaluatedAt(),"Futures universe",r.strategyId(),status,
            "RESEARCH_CANDIDATE".equals(status)?"SETUP":"NONE",r.reasonCode()+" | "+r.inputState()
                +" | Contracts: "+r.contractsResolved()+"; fresh quotes: "+r.freshQuotes()+"; history sessions: "+r.historySessions(),
            r.quoteSource(),null,"futures-analysis-v1");
    }
}
