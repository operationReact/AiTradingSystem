package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxMindEquityLiveFeed;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;

/** Single platform-wide research runtime, independent of customer sessions.
 * Explicit operator activation, no raw market data publication or order authority.
 */
@Service
public final class MindLiveRuntime {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private final UpstoxAnalyticsSource source;
    private final GoldenSourceRightsRepository rights;
    private final GoldenListingIdentityRepository identities;
    private final InstrumentMasterService instruments;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final MindLiveCurrentRoster currentRoster;
    private final boolean enabled;
    private UpstoxMindEquityLiveFeed feed;
    private MindLiveCandleBridge bridge;
    private MindLiveIntradayPipeline pipeline;
    private Instant startedAt;
    private final AtomicLong evaluations=new AtomicLong(), observations=new AtomicLong();
    public record Status(String state, Instant asOf, Instant startedAt, int target,
        UpstoxMindEquityLiveFeed.Progress feed, MindLiveCandleBridge.Progress candles,
        MindLiveIntradayPipeline.Progress processing, MindLiveIntradayPipeline.Performance performance,
        long evaluatedRules,long researchObservations) {}

    public MindLiveRuntime(UpstoxAnalyticsSource source, GoldenSourceRightsRepository rights,
            GoldenListingIdentityRepository identities, InstrumentMasterService instruments,
            MarketSessionCalendar calendar, Clock clock, MindLiveCurrentRoster currentRoster,
            @Value("${MINTTICK_MIND_LIVE_RESEARCH_ENABLED:false}") boolean enabled){
        this.source=source;this.rights=rights;this.identities=identities;this.instruments=instruments;
        this.calendar=calendar;this.clock=clock;this.currentRoster=currentRoster;this.enabled=enabled;
    }

    private boolean permitted(){
        return source.enabled() && rights.isPermitted("UPSTOX","live_equity",
                GoldenSourceRightsRepository.Use.MODEL_INFERENCE,clock.instant());
    }

    public synchronized Status start(Map<String,Long> verifiedKeys,Set<MindLiveResearchEvaluator.Rule> rules){
        requireStartWindow();
        if(verifiedKeys==null||verifiedKeys.isEmpty()||verifiedKeys.size()>1500)
            throw new IllegalArgumentException("invalid roster");
        Instant now=clock.instant();
        Map<Long,MindLiveBarAggregator.Listing> listings=new HashMap<>();
        for(var row:verifiedKeys.entrySet()){
            if(row.getKey()==null||!row.getKey().matches("NSE_EQ\\|IN[A-Z0-9]{10}")||row.getValue()==null)
                throw new IllegalArgumentException("invalid listing key");
            var i=instruments.requireActiveInstrument(row.getValue());
            if(!"NSE".equals(i.exchange())||!"NSE_CM".equals(i.exchangeSegment())
                    ||!i.tradingSymbol().endsWith("-EQ"))throw new IllegalArgumentException("not cash equity");
            var a=identities.resolveExactSymbolAsOf("ANGEL_ONE","NSE",i.symbolToken(),i.tradingSymbol(),now);
            var u=identities.resolveExactSymbolAsOf("UPSTOX","NSE",row.getKey(),i.tradingSymbol(),now);
            if(a.isEmpty()||!a.equals(u)||listings.putIfAbsent(i.id(),new MindLiveBarAggregator.Listing(
                    i.id(),i.tradingSymbol(),i.symbolToken(),i.catalogueVersion()))!=null)
                throw new IllegalArgumentException("unverified or duplicate listing");
        }
        return startVerified(verifiedKeys,listings,rules);
    }

    public record CurrentPreflight(boolean enabled,boolean sourceEnabled,boolean inferencePermitted,
            int eligible,int matched,int unmatched,Instant publishedAt,Instant checkedAt,String sourceSha256){}

    /** Read-only catalogue preflight; no historical records or rights are created. */
    public synchronized CurrentPreflight currentPreflight(){
        var roster=currentRoster.snapshot();
        return new CurrentPreflight(enabled,source.enabled(),permitted(),roster.eligible(),
                roster.matched(),roster.unmatched(),roster.publishedAt(),roster.checkedAt(),roster.sourceSha256());
    }

    /** Current-session activation with server-fetched official roster evidence. */
    public synchronized Status startCurrent(Set<MindLiveResearchEvaluator.Rule> rules){
        requireStartWindow();
        var roster=currentRoster.snapshot();
        Map<String,Long> keys=new HashMap<>();
        Map<Long,MindLiveBarAggregator.Listing> listings=new HashMap<>();
        for(var entry:roster.listings().entrySet()){
            var listing=entry.getValue();
            keys.put(entry.getKey(),listing.instrumentId());
            listings.put(listing.instrumentId(),listing);
        }
        return startVerified(keys,listings,rules);
    }

    private void requireStartWindow(){
        if(!enabled||!permitted())throw new IllegalStateException("live research disabled or source rights unavailable");
        if(feed!=null)throw new IllegalStateException("live research already running");
        Instant now=clock.instant();
        var session=calendar.session(now.atZone(INDIA).toLocalDate());
        if(!session.tradingDay()||now.isAfter(session.open().toInstant().plusSeconds(60))
                ||now.isBefore(session.open().toInstant().minusSeconds(900)))
            throw new IllegalStateException("start near market open; historical prefix recovery required for late start");
    }

    private Status startVerified(Map<String,Long> verifiedKeys,Map<Long,MindLiveBarAggregator.Listing> listings,
            Set<MindLiveResearchEvaluator.Rule> rules){
        requireStartWindow();
        var evaluator=new MindLiveResearchEvaluator(rules,batch->{
            evaluations.addAndGet(batch.results().stream().filter(x->x.outcome()!=MindLiveResearchEvaluator.Outcome.WARMING_UP).count());
            observations.addAndGet(batch.results().stream().filter(x->x.outcome()==MindLiveResearchEvaluator.Outcome.OBSERVATION).count());
        });
        evaluations.set(0);observations.set(0);
        pipeline=new MindLiveIntradayPipeline(1500,listings.keySet(),8,512,evaluator);
        try{
            var aggregator=new MindLiveBarAggregator(listings,pipeline);
            bridge=new MindLiveCandleBridge(verifiedKeys,source::previousEquityMinutes,source::currentSessionMinutes,aggregator,clock,calendar,this::permitted);
            feed=new UpstoxMindEquityLiveFeed(source,clock,verifiedKeys,bridge::onTick);
            startedAt=clock.instant();feed.start();return status();
        }catch(RuntimeException ex){stop();throw ex;}
    }

    public synchronized Status status(){
        return new Status(feed==null?(enabled?"STOPPED":"DISABLED"):feed.progress().state(),
                clock.instant(),startedAt,1500,feed==null?null:feed.progress(),bridge==null?null:bridge.progress(),
                pipeline==null?null:pipeline.progress(),pipeline==null?null:pipeline.performance(),
                evaluations.get(),observations.get());
    }

    @PreDestroy public synchronized void stop(){
        if(feed!=null){feed.close();feed=null;}
        if(bridge!=null){bridge.close();bridge=null;}
        if(pipeline!=null){pipeline.close();pipeline=null;}
        startedAt=null;
    }
}
