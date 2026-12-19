package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.mind.MindEngineObservationStore;
import in.aitradingsystem.mind.MindEngineObservationStore.Observation;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reuses the stored fundamental screening results; never spends provider quota. */
@Component
@ConditionalOnProperty(name="app.mind.fundamental-analysis.enabled",havingValue="true",matchIfMissing=true)
public class MindFundamentalAnalysisScheduler {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final TrendlyneMindResearchFlows research;
    private final MindEngineObservationStore store;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    public MindFundamentalAnalysisScheduler(TrendlyneMindResearchFlows research,MindEngineObservationStore store,
        MarketSessionCalendar calendar,Clock clock){
        this.research=research;this.store=store;this.calendar=calendar;this.clock=clock;
    }
    @Scheduled(fixedDelayString="${app.mind.fundamental-analysis.interval-ms:900000}",initialDelayString="120000")
    public void analyze(){
        Instant now=clock.instant();var local=now.atZone(IST);
        if(!calendar.isTradingDay(local.toLocalDate())||local.toLocalTime().isBefore(LocalTime.of(8,55)))return;
        Instant cycle=local.toLocalDate().atStartOfDay(IST).toInstant();
        if(store.hasCycle("MULTIBAGGER",cycle))return;
        var rows=new ArrayList<Observation>();
        try{
            var result=research.multibagger(2000);
            for(var row:result.rows())rows.add(observation(row,cycle,now));
            if(rows.isEmpty())rows.add(blocked(cycle,now,"NO_STORED_FUNDAMENTAL_EVIDENCE"));
        }catch(RuntimeException ex){rows.clear();rows.add(blocked(cycle,now,"FUNDAMENTAL_SOURCE_UNAVAILABLE"));}
        store.append(rows);
    }
    static Observation observation(TrendlyneMindResearchFlows.MultibaggerRow row,Instant cycle,Instant now){
        var verdict=row.verdict();
        String status=switch(verdict.effect()){
            case SUPPORTS->"RESEARCH_CANDIDATE";case MISSING->"BLOCKED";default->"NO_TRADE";
        };
        String reason=String.join(" | ",verdict.reasons())+" | Provider date: "+verdict.providerAsOf();
        if(!verdict.missing().isEmpty())reason+=" | Missing: "+String.join(", ",verdict.missing());
        return new Observation("MULTIBAGGER",cycle,now,row.stockCode(),"FUNDAMENTAL_QUALITY_V1",status,
            "RESEARCH_CANDIDATE".equals(status)?"QUALITY_SCREEN_SUPPORTS":"NONE",reason,"TRENDLYNE_STORED",null,"fundamental-quality-v1");
    }
    private static Observation blocked(Instant cycle,Instant now,String reason){
        return new Observation("MULTIBAGGER",cycle,now,"Fundamental universe","ENGINE_STATUS","BLOCKED","NONE",reason,"TRENDLYNE_STORED",null,"fundamental-quality-v1");
    }
}
