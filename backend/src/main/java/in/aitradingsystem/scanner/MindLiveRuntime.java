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
    @Value("${app.mind.equity-analysis.enabled:true}")
    private boolean automaticAnalysisEnabled;
    @Value("${app.mind.equity-forward-paper.enabled:false}")
    private boolean forwardPaperEnabled;
    private final in.aitradingsystem.mind.MindLiveResearchSignalStore signals;
    private final in.aitradingsystem.marketdata.MindCanonicalCandleStore canonical;
    private final AtomicLong canonicalInserted=new AtomicLong(),canonicalWithheld=new AtomicLong(),canonicalErrors=new AtomicLong();
    private final AtomicLong persisted=new AtomicLong(),withheld=new AtomicLong(),persistenceFailures=new AtomicLong();
    private MindEquityDataSource source;
    private MindEquityDataSource.Feed feed;
    private MindLiveCandleBridge bridge;
    private MindLiveIntradayPipeline pipeline;
    private Instant startedAt,sessionOpen,sessionClose;
    private int activeTarget=1500;
    private Map<Long,String> activeSymbols=Map.of();
    private Map<Long,RuleBatch> activeResearch=Map.of();
    private Map<Long,MindEquityDataSource.Tick> activeTicks=Map.of();
    private Map<Long,java.util.UUID> activeCatalogue=Map.of();
    private final AtomicLong evaluations=new AtomicLong(), observations=new AtomicLong();
    /** Scheduler observations are process-local, read-only and never execution authority. */
    public enum AutomaticResearchState {
        WAITING_FOR_SESSION, RUNTIME_DISABLED, OWNER_OR_MODE_BLOCKED, MONITORING, WORKER_BLOCKED
    }
    public record AutomaticResearchStatus(boolean enabled, AutomaticResearchState state, Instant checkedAt) {}
    private volatile AutomaticResearchStatus automaticResearchObservation;
    public void recordAutomaticResearchState(AutomaticResearchState state){
        automaticResearchObservation=new AutomaticResearchStatus(true,state,clock.instant());
    }
    private AutomaticResearchStatus automaticResearchStatus(){
        var observation=automaticResearchObservation;
        return automaticAnalysisEnabled && observation!=null ? observation
            : new AutomaticResearchStatus(automaticAnalysisEnabled,null,null);
    }
    public record Status(String state, Instant asOf, Instant startedAt, int target,
        MindEquityDataSource.FeedProgress feed, MindLiveCandleBridge.Progress candles,
        MindLiveIntradayPipeline.Progress processing, MindLiveIntradayPipeline.Performance performance,
        long evaluatedRules,long researchObservations,long canonicalCandlesInserted,long canonicalCandlesWithheld,long canonicalStorageErrors,long persistedSignals,long withheldSignals,long signalPersistenceFailures,String activeDataProvider,
        List<BrokerCapabilityRegistry.Route> capabilityPolicy,List<BrokerCapabilityRegistry.Broker> installedLiveAdapters,
        MindLiveIntradayPipeline.BarCoverage latestClosedBarCoverage, AutomaticResearchStatus automaticResearch) {}

    public MindLiveRuntime(MindMarketDataGateway gateway,MarketSessionCalendar calendar,Clock clock,
            in.aitradingsystem.mind.MindLiveResearchSignalStore signals,
            in.aitradingsystem.marketdata.MindCanonicalCandleStore canonical,
            @Value("${MINTTICK_MIND_LIVE_RESEARCH_ENABLED:false}") boolean enabled){
        this.gateway=gateway;this.calendar=calendar;this.clock=clock;this.enabled=enabled;this.signals=signals;this.canonical=canonical;
    }
    public synchronized Status start(Map<String,Long> verifiedKeys,Set<MindLiveResearchEvaluator.Rule> rules){
        var selected=gateway.select();
        requireStartWindow();
        return startVerified(selected,selected.verifyRoster(verifiedKeys,clock.instant()),rules,1500);
    }
    public record SourcePreflight(boolean runtimeEnabled,boolean running,boolean startWindowOpen,
            MindMarketDataGateway.Readiness sourceReadiness) {}
    public synchronized SourcePreflight sourcePreflight(){
        Instant now=clock.instant();
        var session=calendar.session(now.atZone(INDIA).toLocalDate());
        boolean window=session.tradingDay()&&!now.isBefore(session.open().toInstant().minusSeconds(900))
                &&now.isBefore(session.close().toInstant());
        return new SourcePreflight(enabled,feed!=null,window,gateway.readiness());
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
        return startCurrent(rules,null);
    }
    /** Optional exact cohort target. The legacy full-roster activation remains unchanged. */
    public synchronized Status startCurrent(Set<MindLiveResearchEvaluator.Rule> rules,Integer target){
        if(target!=null&&(target<1||target>1500))throw new IllegalArgumentException("invalid cohort target");
        var selected=gateway.select();
        requireStartWindow();
        var roster=selected.currentRoster().listings();
        return startVerified(selected,target==null?roster:exactCohort(roster,target),rules,target==null?1500:target);
    }
    /** Use actual verified capacity, never represent a smaller cohort as 1500. */
    public synchronized Status startAvailable(Set<MindLiveResearchEvaluator.Rule> rules,int maximum){
        if(maximum<1||maximum>1500)throw new IllegalArgumentException("invalid cohort cap");
        requireStartWindow();
        var selected=gateway.select();
        var roster=selected.currentRoster().listings();
        int count=Math.min(maximum,roster.size());
        if(count<1)throw new IllegalStateException("no verified equities");
        return startVerified(selected,exactCohort(roster,count),rules,count);
    }
    public synchronized Instant researchStartedAt(){return startedAt;}
    public record ForwardQuotes(String provider,Instant startedAt,
            Map<Long,MindEquityDataSource.Tick> ticks,Map<Long,java.util.UUID> catalogue) {}
    /** Bounded in-memory quote snapshot from the existing authorized feed, not another subscription. */
    public synchronized ForwardQuotes forwardQuotes(){
        return new ForwardQuotes(source==null?null:source.broker().name(),startedAt,
                Map.copyOf(activeTicks),activeCatalogue);
    }
    static boolean validForwardTick(MindEquityDataSource.Tick tick,Map<String,Long> keys,Instant now){
        return tick!=null&&tick.instrumentKey()!=null&&keys.containsKey(tick.instrumentKey())
            &&keys.get(tick.instrumentKey())==tick.instrumentId()&&tick.price()!=null&&tick.price().signum()>0
            &&tick.tradedAt()!=null&&tick.feedAt()!=null&&tick.receivedAt()!=null
            &&!tick.tradedAt().isAfter(tick.feedAt())&&!tick.feedAt().isAfter(tick.receivedAt())
            &&!tick.receivedAt().isAfter(now)&&!tick.tradedAt().isBefore(now.minusSeconds(15));
    }
    static Map<String,MindEquityDataSource.Listing> exactCohort(
            Map<String,MindEquityDataSource.Listing> roster,int target){
        if(roster==null||target<1||target>1500||roster.size()<target)
            throw new IllegalArgumentException("insufficient verified equities for requested cohort");
        // Stable selection by verified provider key, not an unverified liquidity ranking.
        var chosen=new java.util.LinkedHashMap<String,MindEquityDataSource.Listing>();
        roster.entrySet().stream().sorted(Map.Entry.comparingByKey()).limit(target)
                .forEach(e->chosen.put(e.getKey(),e.getValue()));
        return Map.copyOf(chosen);
    }
    private void requireStartWindow(){
        if(!enabled)throw new IllegalStateException("live research disabled");
        if(feed!=null)throw new IllegalStateException("live research already running");
        Instant now=clock.instant();
        var session=calendar.session(now.atZone(INDIA).toLocalDate());
        // Late in-session start is allowed until the session closes. Bars before the start
        // are not reconstructed, so the runtime reports a partial session.
        if(!session.tradingDay()||!now.isBefore(session.close().toInstant())
                ||now.isBefore(session.open().toInstant().minusSeconds(900)))
            throw new IllegalStateException("start only during the trading session");
    }
    private Status startVerified(MindEquityDataSource selected,Map<String,MindEquityDataSource.Listing> verified,
            Set<MindLiveResearchEvaluator.Rule> rules,int target){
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
        // Capture a per-run map so a draining old worker cannot contaminate a new run.
        var research=new java.util.concurrent.ConcurrentHashMap<Long,RuleBatch>();
        var evaluator=MindLiveResearchEvaluator.withContext(rules,(context,batch)->{
            research.put(batch.instrumentId(),RuleBatch.from(batch));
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
        pipeline=new MindLiveIntradayPipeline(target,listings.keySet(),8,512,evaluator,clock);
        activeTarget=target;
        var symbols=new HashMap<Long,String>();
        verified.values().forEach(i->symbols.put(i.instrumentId(),i.symbol()));
        activeSymbols=Map.copyOf(symbols);
        activeResearch=research;
        var quotes=new java.util.concurrent.ConcurrentHashMap<Long,MindEquityDataSource.Tick>();
        var catalogue=new HashMap<Long,java.util.UUID>();
        verified.values().forEach(i->catalogue.put(i.instrumentId(),i.catalogueVersion()));
        activeTicks=quotes;activeCatalogue=Map.copyOf(catalogue);
        var session=calendar.session(clock.instant().atZone(INDIA).toLocalDate());
        sessionOpen=session.open().toInstant();sessionClose=session.close().toInstant();
        try{
            var aggregator=new MindLiveBarAggregator(listings,pipeline,selected.candleSource());
            bridge=new MindLiveCandleBridge(keys,(batch,minute)->gateway.previous(selected,batch,minute),
                (key,minute,observed)->gateway.recover(selected,key,minute,observed),aggregator,clock,calendar,
                ()->gateway.permitted(selected),selected.minuteBatchLimit());
            var currentBridge=bridge;
            source=selected;
            feed=selected.feed(keys,tick->{
                Instant now=clock.instant();
                if(forwardPaperEnabled&&validForwardTick(tick,keys,now))
                    quotes.compute(tick.instrumentId(),(id,previous)->previous==null
                        ||tick.tradedAt().isAfter(previous.tradedAt())
                        ||(tick.tradedAt().equals(previous.tradedAt())&&tick.receivedAt().isAfter(previous.receivedAt()))
                        ?tick:previous);
                currentBridge.onTick(tick);
            });
            startedAt=clock.instant();feed.start();return status();
        }catch(RuntimeException ex){stop();throw ex;}
    }
    public synchronized Status status(){
        Instant now=clock.instant();
        var feedProgress=feed==null?null:feed.progress();
        var coverage=latestCoverage(now);
        return new Status(feedProgress==null?(enabled?"STOPPED":"DISABLED"):feedProgress.state(),
                now,startedAt,activeTarget,feedProgress,bridge==null?null:bridge.progress(),
                pipeline==null?null:pipeline.progress(),pipeline==null?null:pipeline.performance(),
                evaluations.get(),observations.get(),canonicalInserted.get(),canonicalWithheld.get(),canonicalErrors.get(),persisted.get(),withheld.get(),persistenceFailures.get(),source==null?null:source.broker().name(),
                gateway.policy(),gateway.installedLiveAdapters(),coverage,automaticResearchStatus());
    }
    public record RuleReceipt(String strategyId,String direction,String outcome) {}
    public record RuleBatch(Instant candleAt,List<RuleReceipt> rules) {
        static RuleBatch from(MindLiveResearchEvaluator.Batch batch){
            return new RuleBatch(batch.candleTime(),batch.results().stream()
                    .map(r->new RuleReceipt(r.rule().strategyId(),r.rule().direction().name(),r.outcome().name()))
                    .toList());
        }
    }
    public record StockResearch(Instant asOf,Instant startedAt,Instant latestClosedBarAt,
            long instrumentId,String symbol,RuleBatch latestResearch) {}
    public synchronized StockResearch stockResearch(long id){
        String symbol=activeSymbols.get(id);
        if(symbol==null)throw new IllegalArgumentException("instrument not in active roster");
        Instant now=clock.instant();
        var coverage=latestCoverage(now);
        return new StockResearch(now,startedAt,coverage==null?null:coverage.candleAt(),
                id,symbol,activeResearch.get(id));
    }
    /** Read-only priorities from this runtime; no extra scanning or provider call. */
    public synchronized MindEnrichmentPriority.Snapshot enrichmentPriority(int limit){
        Instant now=clock.instant();
        var coverage=latestCoverage(now);
        return MindEnrichmentPriority.select(now,coverage==null?null:coverage.candleAt(),
                activeSymbols,activeResearch,limit);
    }
    public record StockActivity(long instrumentId,String symbol,Instant lastAcceptedAt,
            Instant lastCompletedAt,Instant lastFailedAt,String latestBarState) {}
    public record ActivitySnapshot(Instant asOf,Instant startedAt,Instant latestClosedBarAt,
            List<StockActivity> stocks) {}
    public synchronized ActivitySnapshot stockActivity(){
        Instant now=clock.instant();
        var coverage=latestCoverage(now);
        Instant bar=coverage==null?null:coverage.candleAt();
        var stocks=pipeline==null?List.<StockActivity>of():pipeline.instrumentActivity(bar).stream()
                .map(a->new StockActivity(a.instrumentId(),activeSymbols.get(a.instrumentId()),
                        a.lastAcceptedAt(),a.lastCompletedAt(),a.lastFailedAt(),a.latestBarState())).toList();
        return new ActivitySnapshot(now,startedAt,bar,stocks);
    }
    private MindLiveIntradayPipeline.BarCoverage latestCoverage(Instant now){
        if(pipeline==null||sessionOpen==null||sessionClose==null||now.isBefore(sessionOpen.plusSeconds(300))
                ||!now.isBefore(sessionClose))return null;
        long bars=java.time.Duration.between(sessionOpen,now).getSeconds()/300;
        return pipeline.coverageAt(sessionOpen.plusSeconds((bars-1)*300));
    }
    @PreDestroy public synchronized void stop(){
        if(feed!=null){feed.close();feed=null;}
        if(bridge!=null){bridge.close();bridge=null;}
        if(pipeline!=null){pipeline.close();pipeline=null;}
        source=null;startedAt=null;sessionOpen=null;sessionClose=null;activeTarget=1500;activeSymbols=Map.of();activeResearch=Map.of();activeTicks=Map.of();activeCatalogue=Map.of();
    }
}
