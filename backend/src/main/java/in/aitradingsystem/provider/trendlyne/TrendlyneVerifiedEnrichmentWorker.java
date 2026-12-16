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
        // ROEA is the already verified documented token; additional metrics need acceptance.
        lastAttemptedBar=bar;
        var receipt=research.research(snapshot,codes,List.of("roea"));
        latest=new Status(true,receipt.state(),clock.instant(),bar,count,codes.size(),
                receipt.observations().size(),receipt.missingObservations(),receipt.deferredCalls());
    }
    private boolean permitted(Instant now){
        return rights.isPermitted("TRENDLYNE",DOMAIN,GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            &&rights.isPermitted("TRENDLYNE",DOMAIN,GoldenSourceRightsRepository.Use.RAW_RETENTION,now);
    }
    private void record(String state,Instant bar,int count,int mapped){
        latest=new Status(enabled,state,clock.instant(),bar,count,mapped,0,0,0);
    }
}
