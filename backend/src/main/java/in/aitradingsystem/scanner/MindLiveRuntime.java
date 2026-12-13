package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.BrokerCapabilityRegistry;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.marketdata.MindMarketDataGateway;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;

/** Centralized research runtime. Broker credentials, vendor payloads and execution are outside this class. */
@Service
public final class MindLiveRuntime {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private final MindMarketDataGateway gateway;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean enabled;
    private final in.aitradingsystem.mind.MindLiveResearchSignalStore signals;
    private final in.aitradingsystem.marketdata.MindCanonicalCandleStore canonical;
    private final AtomicLong canonicalInserted=new AtomicLong(),canonicalWithheld=new AtomicLong(),canonicalErrors=new AtomicLong();
    private final AtomicLong persisted=new AtomicLong(),withheld=new AtomicLong(),persistenceFailures=new AtomicLong();
    private MindEquityDataSource source;
    private MindEquityDataSource.Feed feed;
    private MindLiveCandleBridge bridge;
    private MindLiveIntradayPipeline pipeline;
    private Instant startedAt;
    private final AtomicLong evaluations=new AtomicLong(), observations=new AtomicLong();
    public record Status(String state, Instant asOf, Instant startedAt, int target,
        MindEquityDataSource.FeedProgress feed, MindLiveCandleBridge.Progress candles,
        MindLiveIntradayPipeline.Progress processing, MindLiveIntradayPipeline.Performance performance,
        long evaluatedRules,long researchObservations,long canonicalCandlesInserted,long canonicalCandlesWithheld,long canonicalStorageErrors,long persistedSignals,long withheldSignals,long signalPersistenceFailures,String activeDataProvider,
        List<BrokerCapabilityRegistry.Route> capabilityPolicy,List<BrokerCapabilityRegistry.Broker> installedLiveAdapters) {}

    public MindLiveRuntime(MindMarketDataGateway gateway,MarketSessionCalendar calendar,Clock clock,
            in.aitradingsystem.mind.MindLiveResearchSignalStore signals,
            in.aitradingsystem.marketdata.MindCanonicalCandleStore canonical,
            @Value("${MINTTICK_MIND_LIVE_RESEARCH_ENABLED:false}") boolean enabled){
        this.gateway=gateway;this.calendar=calendar;this.clock=clock;this.enabled=enabled;this.signals=signals;this.canonical=canonical;
    }
    public synchronized Status start(Map<String,Long> verifiedKeys,Set<MindLiveResearchEvaluator.Rule> rules){
        var selected=gateway.select();
        requireStartWindow();
        return startVerified(selected,selected.verifyRoster(verifiedKeys,clock.instant()),rules);
    }
    public record CurrentPreflight(boolean enabled,boolean sourceEnabled,boolean inferencePermitted,
            int eligible,int matched,int unmatched,Instant publishedAt,Instant checkedAt,String sourceSha256,
            String dataProvider){}
    public synchronized CurrentPreflight currentPreflight(){
        var selected=gateway.preflightSource();
        var roster=selected.currentRoster();
        return new CurrentPreflight(enabled,selected.enabled(),gateway.permitted(selected),roster.eligible(),
                roster.matched(),roster.unmatched(),roster.publishedAt(),roster.checkedAt(),roster.sourceSha256(),
                selected.broker().name());
    }
    public synchronized Status startCurrent(Set<MindLiveResearchEvaluator.Rule> rules){
        var selected=gateway.select();
        requireStartWindow();
        return startVerified(selected,selected.currentRoster().listings(),rules);
    }
    private void requireStartWindow(){
        if(!enabled)throw new IllegalStateException("live research disabled");
        if(feed!=null)throw new IllegalStateException("live research already running");
        Instant now=clock.instant();
        var session=calendar.session(now.atZone(INDIA).toLocalDate());
        if(!session.tradingDay()||now.isAfter(session.open().toInstant().plusSeconds(60))
                ||now.isBefore(session.open().toInstant().minusSeconds(900)))
            throw new IllegalStateException("start near market open; historical prefix recovery required for late start");
    }
    private Status startVerified(MindEquityDataSource selected,Map<String,MindEquityDataSource.Listing> verified,
            Set<MindLiveResearchEvaluator.Rule> rules){
        requireStartWindow();
        if(!gateway.permitted(selected)||verified==null||verified.isEmpty()||verified.size()>1500)
            throw new IllegalArgumentException("invalid or unauthorized live roster");
        Map<String,Long> keys=new HashMap<>();
        Map<Long,MindLiveBarAggregator.Listing> listings=new HashMap<>();
        verified.forEach((key,i)->{
            if(key==null||key.isBlank()||i==null||listings.putIfAbsent(i.instrumentId(),
                new MindLiveBarAggregator.Listing(i.instrumentId(),i.symbol(),i.exchangeToken(),i.catalogueVersion()))!=null)
                throw new IllegalArgumentException("invalid or duplicate roster");
            keys.put(key,i.instrumentId());
        });
        var evaluator=MindLiveResearchEvaluator.withContext(rules,(context,batch)->{
            evaluations.addAndGet(batch.results().stream().filter(x->x.outcome()!=MindLiveResearchEvaluator.Outcome.WARMING_UP).count());
            observations.addAndGet(batch.results().stream().filter(x->x.outcome()==MindLiveResearchEvaluator.Outcome.OBSERVATION).count());
            try{var stored=canonical.record(selected.broker(),context);canonicalInserted.addAndGet(stored.inserted());
                if(stored.withheld()>0){canonicalWithheld.incrementAndGet();withheld.addAndGet(batch.results().stream().filter(x->x.outcome()==MindLiveResearchEvaluator.Outcome.OBSERVATION).count());return;}}
            catch(RuntimeException failure){canonicalErrors.incrementAndGet();return;}
            try{var receipt=signals.record(selected.broker(),selected.candleSource(),context,batch);
                persisted.addAndGet(receipt.inserted());withheld.addAndGet(receipt.withheld());}
            catch(RuntimeException failure){persistenceFailures.incrementAndGet();}
        });
        evaluations.set(0);observations.set(0);canonicalInserted.set(0);canonicalWithheld.set(0);canonicalErrors.set(0);persisted.set(0);withheld.set(0);persistenceFailures.set(0);
        pipeline=new MindLiveIntradayPipeline(1500,listings.keySet(),8,512,evaluator);
        try{
            var aggregator=new MindLiveBarAggregator(listings,pipeline,selected.candleSource());
            bridge=new MindLiveCandleBridge(keys,(batch,minute)->gateway.previous(selected,batch,minute),
                (key,minute,observed)->gateway.recover(selected,key,minute,observed),aggregator,clock,calendar,
                ()->gateway.permitted(selected),selected.minuteBatchLimit());
            var currentBridge=bridge;
            source=selected;
            feed=selected.feed(keys,currentBridge::onTick);
            startedAt=clock.instant();feed.start();return status();
        }catch(RuntimeException ex){stop();throw ex;}
    }
    public synchronized Status status(){
        return new Status(feed==null?(enabled?"STOPPED":"DISABLED"):feed.progress().state(),
                clock.instant(),startedAt,1500,feed==null?null:feed.progress(),bridge==null?null:bridge.progress(),
                pipeline==null?null:pipeline.progress(),pipeline==null?null:pipeline.performance(),
                evaluations.get(),observations.get(),canonicalInserted.get(),canonicalWithheld.get(),canonicalErrors.get(),persisted.get(),withheld.get(),persistenceFailures.get(),source==null?null:source.broker().name(),
                gateway.policy(),gateway.installedLiveAdapters());
    }
    @PreDestroy public synchronized void stop(){
        if(feed!=null){feed.close();feed=null;}
        if(bridge!=null){bridge.close();bridge=null;}
        if(pipeline!=null){pipeline.close();pipeline=null;}
        source=null;startedAt=null;
    }
}
