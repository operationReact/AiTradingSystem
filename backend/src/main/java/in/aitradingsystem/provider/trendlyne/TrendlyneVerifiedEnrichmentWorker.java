package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.scanner.MindLiveRuntime;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Optional personal research enrichment. Never executes on the feed or evaluator thread.
 * Existing quota gateway remains the sole paid-call reservation path. No trade authority.
 */
@Service
public final class TrendlyneVerifiedEnrichmentWorker {
    static final String DOMAIN="stock_parameters";
    // Exact tokens from the previously observed nine-metric provider contract.
    // Exclude currentprice: the broker feed is authoritative for intraday quotes.
    // Daily RSI/MACD are reference research, not local five-minute features.
    static final List<String> RESEARCH_METRICS=List.of("roea","pettm","pbva",
            "tldurabilitymetric","sra","rsi","macd","macdsignal");
    private final boolean enabled;
    private final MindLiveRuntime runtime;
    private final InstrumentMasterService instruments;
    private final GoldenListingIdentityRepository identities;
    private final GoldenSourceRightsRepository rights;
    private final TrendlyneMindResearchService research;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final AtomicBoolean busy=new AtomicBoolean();
    private final ExecutorService executor;
    private volatile Status latest;
    private Instant lastAttemptedBar;
    /** One bounded research batch, not a live quote or an execution signal.
     * Acquisition is the time of the provider read, not the observation's market timestamp.
     */
    public record ResearchObservation(long instrumentId,java.util.UUID catalogueVersion,
            java.util.UUID listingId,String providerCode,String parameter,java.math.BigDecimal value,
            Instant acquiredAt,Instant candidateBarAt){}
    public record ResearchSnapshot(Instant acquiredAt,Instant candidateBarAt,List<ResearchObservation> observations){
        public ResearchSnapshot{observations=List.copyOf(observations);}
    }
    private volatile ResearchSnapshot evidence=new ResearchSnapshot(null,null,List.of());
    /** No provider call, new scan or retained raw payload. Fail closed on stale or revoked data. */
    public ResearchSnapshot researchSnapshot(){
        var current=evidence;
        Instant now=clock.instant();
        if(!enabled||current.acquiredAt()==null||current.acquiredAt().isAfter(now)
                ||!now.isBefore(current.acquiredAt().plusSeconds(300))
                ||current.candidateBarAt()==null||!now.isBefore(current.candidateBarAt().plusSeconds(600))
                ||!calendar.isInsideCashSession(now)||!permitted(now))
            return new ResearchSnapshot(null,null,List.of());
        return current;
    }
    public record Status(boolean enabled,String state,Instant checkedAt,Instant candleAt,
            int candidates,int mapped,int receivedMetrics,int missingMetrics,long deferredCalls){}
    @Autowired
    public TrendlyneVerifiedEnrichmentWorker(
            @Value("${MINTTICK_TRENDLYNE_AUTO_ENRICHMENT_ENABLED:false}") boolean enabled,
            MindLiveRuntime runtime,InstrumentMasterService instruments,GoldenListingIdentityRepository identities,
            GoldenSourceRightsRepository rights,TrendlyneMindResearchService research,MarketSessionCalendar calendar){
        this(enabled,runtime,instruments,identities,rights,research,calendar,Clock.systemUTC());
    }
    TrendlyneVerifiedEnrichmentWorker(boolean enabled,MindLiveRuntime runtime,InstrumentMasterService instruments,
            GoldenListingIdentityRepository identities,GoldenSourceRightsRepository rights,
            TrendlyneMindResearchService research,MarketSessionCalendar calendar,Clock clock){
        this.enabled=enabled;this.runtime=runtime;this.instruments=instruments;this.identities=identities;
        this.rights=rights;this.research=research;this.calendar=calendar;this.clock=clock;
        this.executor=enabled?Executors.newSingleThreadExecutor(r->{
            Thread thread=new Thread(r,"mind-trendlyne-enrichment");thread.setDaemon(true);return thread;
        }):null;
        latest=new Status(enabled,enabled?"NOT_RUN":"DISABLED",null,null,0,0,0,0,0);
    }

    public Status status(){return latest;}

    @Scheduled(initialDelay=60000,fixedDelay=60000)
    public void schedule(){
        if(!enabled||!busy.compareAndSet(false,true))return;
        try{
            executor.execute(()->{
                try{runOnce();}
                catch(RuntimeException ex){record("READINESS_UNAVAILABLE",null,0,0);}
                finally{busy.set(false);}
            });
        }catch(java.util.concurrent.RejectedExecutionException ex){busy.set(false);}
    }
    @PreDestroy public void close(){if(executor!=null)executor.shutdownNow();}

    // One worker only; package-private for deterministic tests.
    void runOnce(){
        if(!enabled)return;
        Instant now=clock.instant();
        if(!calendar.isInsideCashSession(now)){record("MARKET_CLOSED",null,0,0);return;}
        if(!permitted(now)){record("SOURCE_USE_UNVERIFIED",null,0,0);return;}
        var snapshot=runtime.enrichmentPriority(200);
        now=clock.instant();
        Instant bar=snapshot.candleAt();
        int count=snapshot.candidates().size();
        if(bar==null||snapshot.asOf()==null||snapshot.asOf().isAfter(now)
                ||snapshot.asOf().isBefore(now.minusSeconds(30))
                ||bar.isAfter(now.minusSeconds(300))||!bar.isAfter(now.minusSeconds(600))){
            record("NO_FRESH_BAR",bar,count,0);return;
        }
        if(count==0){record("NO_CANDIDATES",bar,0,0);return;}
        if(lastAttemptedBar!=null&&!bar.isAfter(lastAttemptedBar))return;
        var ids=new HashSet<Long>();
        for(var candidate:snapshot.candidates())if(!ids.add(candidate.instrumentId())||candidate.instrumentId()<1)
            throw new IllegalArgumentException("Duplicate or invalid candidate");
        var active=instruments.activeInstrumentsByIds(ids);
        var requests=new ArrayList<GoldenListingIdentityRepository.TrendlyneAliasRequest>();
        var codes=new HashMap<Long,String>();
        var duplicated=new HashSet<String>();
        var seen=new HashSet<String>();
        for(var candidate:snapshot.candidates()){
            var i=active.get(candidate.instrumentId());
            if(i==null||i.id()!=candidate.instrumentId()||i.catalogueVersion()==null
                    ||!"NSE".equals(i.exchange())||!"NSE_CM".equals(i.exchangeSegment())
                    ||i.expiry()!=null||i.symbolToken()==null||!candidate.symbol().equals(i.tradingSymbol())
                    ||!i.tradingSymbol().endsWith("-EQ"))continue;
            String code=i.tradingSymbol().substring(0,i.tradingSymbol().length()-3);
            if(!code.matches("[A-Za-z0-9_.&-]{1,80}"))continue;
            if(!seen.add(code))duplicated.add(code);
            requests.add(new GoldenListingIdentityRepository.TrendlyneAliasRequest(i.id(),i.symbolToken(),i.tradingSymbol(),code));
        }
        requests.removeIf(r->duplicated.contains(r.providerCode()));
        var bindings=identities.resolveTrendlyneAliasesAsOf(requests,now);
        for(var request:requests)if(bindings.containsKey(request.instrumentId()))codes.put(request.instrumentId(),request.providerCode());
        if(codes.isEmpty()){record("NO_VERIFIED_IDENTITIES",bar,count,0);return;}
        Instant before=clock.instant();
        if(!calendar.isInsideCashSession(before)||!bar.isAfter(before.minusSeconds(600))
                ||!permitted(before)){record("EVIDENCE_EXPIRED",bar,count,codes.size());return;}
        // One attempt per completed bar. The existing service further limits one batch
        // per five-minute window and preserves original acquisition time on reuse.
        // Batch the previously observed research tokens in the same quota slot.
        lastAttemptedBar=bar;
        var receipt=research.researchVerifiedCandidates(snapshot,codes,RESEARCH_METRICS);
        Instant completed=clock.instant();
        var observations=new ArrayList<ResearchObservation>();
        if(("NORMALIZED".equals(receipt.state())||"REUSED".equals(receipt.state()))
                &&receipt.acquiredAt()!=null&&!receipt.acquiredAt().isAfter(completed)
                &&completed.isBefore(receipt.acquiredAt().plusSeconds(300))
                &&completed.isBefore(bar.plusSeconds(600))&&permitted(completed)){
            var byCode=new HashMap<String,Long>();
            codes.forEach((id,code)->byCode.put(code,id));
            var unique=new HashSet<String>();
            var currentActive=instruments.activeInstrumentsByIds(codes.keySet());
            for(var value:receipt.observations()){
                Long id=byCode.get(value.stockCode());
                if(id==null||!RESEARCH_METRICS.contains(value.parameter())||value.value()==null)continue;
                var original=active.get(id);var current=currentActive.get(id);
                if(current==null||!original.catalogueVersion().equals(current.catalogueVersion())
                        ||!original.tradingSymbol().equals(current.tradingSymbol()))continue;
                if(unique.add(value.stockCode()+":"+value.parameter()))
                    observations.add(new ResearchObservation(id,original.catalogueVersion(),bindings.get(id),
                        value.stockCode(),value.parameter(),value.value(),receipt.acquiredAt(),bar));
            }
        }
        evidence=new ResearchSnapshot(receipt.acquiredAt(),bar,observations);
        latest=new Status(true,receipt.state(),completed,bar,count,codes.size(),
                observations.size(),Math.max(0,receipt.requestedObservations()-observations.size()),receipt.deferredCalls());
    }
    private boolean permitted(Instant now){
        return rights.isPermitted("TRENDLYNE",DOMAIN,GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            &&rights.isPermitted("TRENDLYNE",DOMAIN,GoldenSourceRightsRepository.Use.RAW_RETENTION,now);
    }
    private void record(String state,Instant bar,int count,int mapped){
        latest=new Status(enabled,state,clock.instant(),bar,count,mapped,0,0,0);
    }
}
