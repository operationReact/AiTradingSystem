package in.aitradingsystem.marketdata;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import static in.aitradingsystem.marketdata.BrokerCapabilityRegistry.Capability.*;

/** Select one compatible source per session, centralize use checks and coalesce concurrent identical reads.
 * No silent mid-session source switch, retention grant, credentials, or broker order calls. */
@Service
public final class MindMarketDataGateway {
    private final BrokerCapabilityRegistry registry;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    private final Map<BrokerCapabilityRegistry.Broker,MindEquityDataSource> adapters;
    private record Request(BrokerCapabilityRegistry.Broker broker,List<String> keys,Instant minute,boolean recovery) {}
    private final ConcurrentHashMap<Request,CompletableFuture<List<MindEquityDataSource.Minute>>> inFlight=new ConcurrentHashMap<>();
    private final java.util.concurrent.Semaphore requestSlots=new java.util.concurrent.Semaphore(64);
    public MindMarketDataGateway(BrokerCapabilityRegistry registry,GoldenSourceRightsRepository rights,
            Clock clock,List<MindEquityDataSource> adapters){
        this.registry=registry;this.rights=rights;this.clock=clock;
        var map=new EnumMap<BrokerCapabilityRegistry.Broker,MindEquityDataSource>(BrokerCapabilityRegistry.Broker.class);
        for(var adapter:adapters)if(map.putIfAbsent(adapter.broker(),adapter)!=null)
            throw new IllegalArgumentException("Duplicate live data adapter");
        this.adapters=Map.copyOf(map);
    }
    public List<BrokerCapabilityRegistry.Route> policy(){return registry.routes();}
    public List<BrokerCapabilityRegistry.Broker> installedLiveAdapters(){return adapters.keySet().stream().sorted().toList();}
    private boolean compatible(BrokerCapabilityRegistry.Broker broker){
        return registry.route(LIVE_EQUITY).candidates().contains(broker)
                &&registry.route(INTRADAY_CANDLES).candidates().contains(broker)
                &&registry.route(SESSION_RECOVERY).candidates().contains(broker);
    }
    public boolean permitted(MindEquityDataSource adapter){
        return adapter!=null&&adapters.get(adapter.broker())==adapter&&compatible(adapter.broker())&&adapter.enabled()
                &&rights.isPermitted(adapter.broker().name(),"live_equity",
                    GoldenSourceRightsRepository.Use.MODEL_INFERENCE,clock.instant());
    }
    public enum ReadinessState { ADAPTER_MISSING, INCOMPATIBLE_ROUTES, SOURCE_DISABLED, RIGHTS_UNAVAILABLE, INFERENCE_NOT_PERMITTED, POLICY_READY }
    public record SourceReadiness(String broker,ReadinessState state) {}
    public record Readiness(Instant asOf,List<SourceReadiness> sources,String preferredPolicyReadySource) {
        public Readiness { sources=List.copyOf(sources); }
    }
    /**
     * Inspect the actual configured source order without downloading a roster,
     * opening a feed or placing an order. POLICY_READY is not live connectivity
     * or roster acceptance. Runtime authorization remains independently checked.
     */
    public Readiness readiness(){
        Instant now=clock.instant();
        var sources=new java.util.ArrayList<SourceReadiness>();
        String preferred=null;
        for(var broker:registry.route(LIVE_EQUITY).candidates()){
            var adapter=adapters.get(broker);
            ReadinessState state;
            if(adapter==null)state=ReadinessState.ADAPTER_MISSING;
            else if(!compatible(broker))state=ReadinessState.INCOMPATIBLE_ROUTES;
            else if(!adapter.enabled())state=ReadinessState.SOURCE_DISABLED;
            else {
                try{
                    state=rights.isPermitted(broker.name(),"live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
                            ?ReadinessState.POLICY_READY:ReadinessState.INFERENCE_NOT_PERMITTED;
                }catch(RuntimeException ex){state=ReadinessState.RIGHTS_UNAVAILABLE;}
            }
            if(preferred==null&&state==ReadinessState.POLICY_READY)preferred=broker.name();
            sources.add(new SourceReadiness(broker.name(),state));
        }
        return new Readiness(now,sources,preferred);
    }
    /** Public catalogue preflight is separate from permission to consume live prices. */
    public MindEquityDataSource preflightSource(){
        return registry.route(LIVE_EQUITY).candidates().stream().filter(this::compatible)
                .map(adapters::get).filter(java.util.Objects::nonNull).findFirst()
                .orElseThrow(()->new IllegalStateException("MIND_LIVE_ADAPTER_UNAVAILABLE"));
    }
    public MindEquityDataSource select(){
        return registry.route(LIVE_EQUITY).candidates().stream().filter(this::compatible)
                .map(adapters::get).filter(java.util.Objects::nonNull).filter(this::permitted).findFirst()
                .orElseThrow(()->new IllegalStateException("MIND_LIVE_SOURCE_UNAVAILABLE"));
    }
    private void require(MindEquityDataSource source){
        if(!permitted(source))throw new IllegalStateException("MIND_SOURCE_USE_UNAVAILABLE");
    }
    public List<MindEquityDataSource.Minute> previous(MindEquityDataSource source,List<String> keys,Instant minute){
        if(keys==null||keys.isEmpty()||keys.size()>source.minuteBatchLimit()||keys.stream().distinct().count()!=keys.size())
            throw new IllegalArgumentException("Invalid minute request");
        var ordered=keys.stream().sorted().toList();
        return read(source,new Request(source.broker(),ordered,minute,false),()->source.previousMinutes(ordered,minute));
    }
    public List<MindEquityDataSource.Minute> recover(MindEquityDataSource source,String key,Instant minute,Instant observed){
        return read(source,new Request(source.broker(),List.of(key),minute,true),()->source.recoverMinutes(key,minute,observed));
    }
    private List<MindEquityDataSource.Minute> read(MindEquityDataSource source,Request key,
            Supplier<List<MindEquityDataSource.Minute>> load){
        require(source);
        var candidate=new CompletableFuture<List<MindEquityDataSource.Minute>>();
        var existing=inFlight.putIfAbsent(key,candidate);
        if(existing!=null){
            try{var result=existing.join();require(source);return result;}
            catch(CompletionException ex){if(ex.getCause() instanceof RuntimeException r)throw r;throw ex;}
        }
        boolean acquired=requestSlots.tryAcquire();
        try{
            if(!acquired)throw new IllegalStateException("MIND_DATA_GATEWAY_BUSY");
            require(source);
            var data=List.copyOf(load.get());
            require(source);
            candidate.complete(data);return data;
        }catch(RuntimeException|Error failure){candidate.completeExceptionally(failure);throw failure;}
        finally{if(acquired)requestSlots.release();inFlight.remove(key,candidate);}
    }
}
