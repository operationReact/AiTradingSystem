package in.aitradingsystem.provider.upstox;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.BrokerCapabilityRegistry;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.scanner.MindLiveCurrentRoster;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/** Existing Upstox transports and identity checks behind the common adapter contract. */
@Component
public final class UpstoxMindDataAdapter implements MindEquityDataSource {
    private final UpstoxAnalyticsSource source;
    private final MindLiveCurrentRoster roster;
    private final GoldenListingIdentityRepository identities;
    private final InstrumentMasterService instruments;
    private final Clock clock;
    public UpstoxMindDataAdapter(UpstoxAnalyticsSource source,MindLiveCurrentRoster roster,
            GoldenListingIdentityRepository identities,InstrumentMasterService instruments,Clock clock){
        this.source=source;this.roster=roster;this.identities=identities;this.instruments=instruments;this.clock=clock;
    }
    public BrokerCapabilityRegistry.Broker broker(){return BrokerCapabilityRegistry.Broker.UPSTOX;}
    public boolean enabled(){return source.enabled();}
    public int minuteBatchLimit(){return 500;}
    public String candleSource(){return "UPSTOX_FINALIZED_MINUTE_AGGREGATE";}
    public Roster currentRoster(){
        var s=roster.snapshot();var map=new HashMap<String,Listing>();
        s.listings().forEach((key,row)->map.put(key,new Listing(row.instrumentId(),row.symbol(),row.token(),row.catalogueVersion())));
        return new Roster(s.publishedAt(),s.checkedAt(),s.sourceSha256(),s.eligible(),map);
    }
    public Map<String,Listing> verifyRoster(Map<String,Long> requested,Instant now){
        if(requested==null||requested.isEmpty()||requested.size()>1500)throw new IllegalArgumentException("invalid roster");
        var result=new HashMap<String,Listing>();var seen=new HashSet<Long>();
        for(var row:requested.entrySet()){
            if(row.getKey()==null||!row.getKey().matches("NSE_EQ\\|IN[A-Z0-9]{10}")||row.getValue()==null)
                throw new IllegalArgumentException("invalid listing key");
            var i=instruments.requireActiveInstrument(row.getValue());
            if(!"NSE".equals(i.exchange())||!"NSE_CM".equals(i.exchangeSegment())||!i.tradingSymbol().endsWith("-EQ"))
                throw new IllegalArgumentException("not cash equity");
            var a=identities.resolveExactSymbolAsOf("ANGEL_ONE","NSE",i.symbolToken(),i.tradingSymbol(),now);
            var u=identities.resolveExactSymbolAsOf("UPSTOX","NSE",row.getKey(),i.tradingSymbol(),now);
            if(a.isEmpty()||!a.equals(u)||!seen.add(i.id()))throw new IllegalArgumentException("unverified or duplicate listing");
            result.put(row.getKey(),new Listing(i.id(),i.tradingSymbol(),i.symbolToken(),i.catalogueVersion()));
        }
        return Map.copyOf(result);
    }
    public Feed feed(Map<String,Long> keys,Consumer<Tick> sink){
        var delegate=new UpstoxMindEquityLiveFeed(source,clock,keys,t->sink.accept(
                new Tick(t.instrumentId(),t.instrumentKey(),t.tradedAt(),t.feedAt(),t.receivedAt(),t.price(),t.cumulativeVolume())));
        return new Feed(){
            public void start(){delegate.start();}
            public FeedProgress progress(){var p=delegate.progress();return new FeedProgress(
                p.state(),p.subscriptions(),p.observed(),p.fresh(),p.frames(),p.rejected(),p.reconnects());}
            public void close(){delegate.close();}
        };
    }
    private static Minute normalize(UpstoxAnalyticsSource.EquityMinute m){
        return new Minute(m.key(),m.start(),m.open(),m.high(),m.low(),m.close(),m.volume());
    }
    public List<Minute> previousMinutes(List<String> keys,Instant minute){
        try{return source.previousEquityMinutes(keys,minute).stream().map(UpstoxMindDataAdapter::normalize).toList();}
        catch(IllegalStateException e){if("UPSTOX_RATE_LIMITED".equals(e.getMessage()))throw new RateLimited();throw e;}
    }
    public List<Minute> recoverMinutes(String key,Instant through,Instant observedAt){
        try{return source.currentSessionMinutes(key,through,observedAt).stream().map(UpstoxMindDataAdapter::normalize).toList();}
        catch(IllegalStateException e){if("UPSTOX_RATE_LIMITED".equals(e.getMessage()))throw new RateLimited();throw e;}
    }
}
