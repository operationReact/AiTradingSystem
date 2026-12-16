package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Internal, read-only discovery preview. A symbol match is not proof of issuer
 * continuity, provider entitlement or permission to enrich automatically.
 * No new provider calls, public endpoint, durable mappings or trading decisions.
 */
@Service
public final class TrendlyneCandidateIdentityPreview {
    public enum State { INSTRUMENT_UNAVAILABLE, AMBIGUOUS, NO_CACHED_EVIDENCE, SYMBOL_MATCH_REVIEW_REQUIRED }
    public record Candidate(long instrumentId,String symbol,UUID catalogueVersion,
            State state,String proposedProviderCode){}
    public record Preview(Instant asOf,List<Candidate> candidates){
        public Preview{candidates=List.copyOf(candidates);}
    }
    private record Entity(String nse,String bse,String name){}
    private final InstrumentMasterService instruments;
    private final TrendlyneCategoryResearchService categories;
    public TrendlyneCandidateIdentityPreview(InstrumentMasterService instruments,TrendlyneCategoryResearchService categories){
        this.instruments=instruments;this.categories=categories;
    }

    public Preview preview(MindEnrichmentPriority.Snapshot snapshot){
        if(snapshot==null||snapshot.asOf()==null||snapshot.candidates().size()>200)
            throw new IllegalArgumentException("Bounded snapshot required");
        if(snapshot.candidates().isEmpty())return new Preview(snapshot.asOf(),List.of());
        var ids=new HashSet<Long>();
        for(var candidate:snapshot.candidates()){
            if(candidate.instrumentId()<1||!ids.add(candidate.instrumentId()))
                throw new IllegalArgumentException("Invalid candidate identity");
        }
        var active=instruments.activeInstrumentsByIds(ids);
        return match(snapshot,active,categories.cachedEntitySearches());
    }

    static Preview match(MindEnrichmentPriority.Snapshot snapshot,Map<Long,Instrument> active,
            List<TrendlyneCategoryResearchService.Receipt> receipts){
        var byCode=new HashMap<String,HashSet<Entity>>();
        for(var r:receipts){
            if(r.category()!=TrendlyneCategoryResearchService.Category.ENTITY_SEARCH
                    ||!"CATEGORY_DATA_RECEIVED".equals(r.state())||r.partial()||!r.cached()
                    ||r.acquiredAt()==null||r.acquiredAt().isAfter(snapshot.asOf())
                    ||!snapshot.asOf().isBefore(r.acquiredAt().plus(Duration.ofMinutes(5))))continue;
            var rows=r.tables().get("entities");
            if(rows==null||!rows.isArray())continue;
            for(var row:rows){
                String code=row.path("nse_code").asText("");
                String bse=row.path("bse_code").asText("");
                String name=row.path("name").asText("");
                if(!code.matches("[A-Za-z0-9_.&-]{1,128}")||name.isBlank())continue;
                byCode.computeIfAbsent(code,k->new HashSet<>()).add(new Entity(code,bse,name));
            }
        }
        var codeCounts=new HashMap<String,Integer>();
        for(var candidate:snapshot.candidates()){
            var code=base(active.get(candidate.instrumentId()),candidate);
            if(code!=null)codeCounts.merge(code,1,Integer::sum);
        }
        var results=new ArrayList<Candidate>();
        for(var candidate:snapshot.candidates()){
            var instrument=active.get(candidate.instrumentId());
            String code=base(instrument,candidate);
            var version=instrument==null?null:instrument.catalogueVersion();
            State state;
            if(code==null)state=State.INSTRUMENT_UNAVAILABLE;
            else if(codeCounts.getOrDefault(code,0)>1||byCode.getOrDefault(code,new HashSet<>()).size()>1)
                state=State.AMBIGUOUS;
            else if(!byCode.containsKey(code))state=State.NO_CACHED_EVIDENCE;
            else state=State.SYMBOL_MATCH_REVIEW_REQUIRED;
            results.add(new Candidate(candidate.instrumentId(),candidate.symbol(),version,state,
                    state==State.SYMBOL_MATCH_REVIEW_REQUIRED?code:null));
        }
        return new Preview(snapshot.asOf(),results);
    }
    private static String base(Instrument i,MindEnrichmentPriority.Candidate c){
        if(i==null||i.id()!=c.instrumentId()||i.catalogueVersion()==null||i.symbolToken()==null
                ||!"NSE".equals(i.exchange())||!"NSE_CM".equals(i.exchangeSegment())
                ||i.expiry()!=null||i.tradingSymbol()==null||!i.tradingSymbol().equals(c.symbol())
                ||!i.tradingSymbol().endsWith("-EQ"))return null;
        String base=i.tradingSymbol().substring(0,i.tradingSymbol().length()-3);
        return base.matches("[A-Za-z0-9_.&-]{1,128}")?base:null;
    }
}
