package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;

/** Explicit, internal, read-only Mind research categories. No scheduler,
 * startup request, portfolio mutation, public customer edge or trading signal.
 * All attempted tool calls go through the existing durable quota gateway.
 * Bounded short-lived research cache; no persistence or provider-response logs. */
@Service
public final class TrendlyneCategoryResearchService {
    public enum Category {
        ENTITY_SEARCH, PARAMETER_SEARCH, OVERVIEW, TECHNICAL, NEWS, EVENTS,
        SHAREHOLDING, INSIDER, BULK_BLOCK, DOCUMENTS, SEMANTIC_STOCKS, INDEX_UNDERLYING,
        WEEKLY_OHLC, MONTHLY_OHLC, IPO, PORTFOLIO, WATCHLIST
    }
    public record Receipt(String state, Category category, Instant acquiredAt, boolean partial,
            boolean cached, Map<String,String> sections, Map<String,JsonNode> tables) {}
    private record Key(String plan, Category category, String subject) {}
    private record Entry(Instant attemptedAt, Receipt receipt) {}
    private static final Duration REUSE=Duration.ofMinutes(5);
    private static final int MAX_ENTRIES=32;
    private final TrendlynePersonalQuotaGateway gateway;
    private final ReentrantLock lock=new ReentrantLock();
    private final LinkedHashMap<Key,Entry> cache=new LinkedHashMap<>(32,0.75f,true);

    public TrendlyneCategoryResearchService(TrendlynePersonalQuotaGateway gateway) {
        this.gateway=gateway;
    }

    public Receipt research(Category category,String subject) {
        return researchInternal(category,subject,false);
    }

    /** Explicit authenticated owner request. The requested category itself is
     * validated, so it needs no separate paid numeric probe after restart or
     * expiry. A category receipt does not certify numeric connectivity or
     * authorize the automatic worker. The controller enforces owner identity. */
    public Receipt researchForOwner(Category category,String subject) {
        return researchInternal(category,subject,true);
    }

    private Receipt researchInternal(Category category,String subject,boolean explicitOwnerRequest) {
        if(category==null) throw new IllegalArgumentException("Missing research category");
        boolean restricted=switch(category) {
            case WEEKLY_OHLC,MONTHLY_OHLC,IPO,PORTFOLIO,WATCHLIST -> true;
            default -> false;
        };
        String value=subject==null?"":subject.strip();
        TrendlyneToolRequest request=restricted?null:request(category,value);
        if(!lock.tryLock()) return empty(category,"IN_PROGRESS");
        try {
            var status=gateway.status();
            if(!status.enabled() || status.remainingLocalCalls()==null)
                return empty(category,status.state());
            // Actual PRO responses returned code 1013. Do not spend quota
            // on tools known to be restricted, or promise untested MAX access.
            if(restricted) return empty(category,"PRO".equals(status.plan())?"PLAN_RESTRICTED":"NOT_CERTIFIED");
            if(!status.providerConnectivityVerified() && !explicitOwnerRequest)
                return empty(category,"CONNECTIVITY_UNVERIFIED");
            var now=Instant.now();
            cache.entrySet().removeIf(e->!now.isBefore(e.getValue().attemptedAt().plus(REUSE)));
            var key=new Key(status.plan(),category,value);
            var cached=cache.get(key);
            if(cached!=null) return copy(cached.receipt(),true);
            if(status.remainingLocalCalls()<=0) return empty(category,"QUOTA_EXHAUSTED");
            var outcome=gateway.execute(request);
            Receipt receipt;
            if(outcome.state()!=TrendlynePersonalQuotaGateway.State.RECEIVED) {
                receipt=empty(category,outcome.state().name());
            } else {
                try {
                    var evidence=TrendlyneCategoryEvidence.extract(category,value,
                        TrendlyneAcceptanceEvidence.categoryPayload(outcome.data()));
                    receipt=new Receipt(evidence.partial()?"PARTIAL_COVERAGE":"CATEGORY_DATA_RECEIVED",
                        category,Instant.now(),evidence.partial(),false,evidence.sections(),evidence.tables());
                } catch(TrendlyneAcceptanceEvidence.PlanRestricted ex) {
                    receipt=empty(category,"PLAN_RESTRICTED");
                } catch(RuntimeException ex) {
                    receipt=empty(category,"RESPONSE_UNVERIFIED");
                }
            }
            cache.put(key,new Entry(Instant.now(),copy(receipt,false)));
            while(cache.size()>MAX_ENTRIES) cache.remove(cache.keySet().iterator().next());
            return receipt;
        } finally { lock.unlock(); }
    }

    /**
     * Existing server-owned entity search receipts only. No provider call, quota
     * reservation or TTL extension. Never wait behind network I/O.
     * These are discovery hints, not canonical issuer identity attestations.
     */
    List<Receipt> cachedEntitySearches() {
        if(!lock.tryLock()) return List.of();
        try {
            var status=gateway.status();
            if(!status.enabled() || !status.providerConnectivityVerified()
                    || status.remainingLocalCalls()==null) return List.of();
            var now=Instant.now();
            return cache.entrySet().stream()
                .filter(e -> e.getKey().category()==Category.ENTITY_SEARCH
                    && java.util.Objects.equals(status.plan(),e.getKey().plan())
                    && now.isBefore(e.getValue().attemptedAt().plus(REUSE))
                    && "CATEGORY_DATA_RECEIVED".equals(e.getValue().receipt().state())
                    && !e.getValue().receipt().partial())
                .map(e -> copy(e.getValue().receipt(),true)).toList();
        } finally { lock.unlock(); }
    }

    /** Nonblocking, quota-free read of a verified existing receipt. No refresh or TTL extension. */
    Receipt cachedResearch(Category category,String subject){
        if(!lock.tryLock())return null;
        try{
            var status=gateway.status();
            if(!status.enabled()||!status.providerConnectivityVerified())return null;
            var entry=cache.get(new Key(status.plan(),category,subject));
            if(entry==null||!Instant.now().isBefore(entry.attemptedAt().plus(REUSE))
                ||!"CATEGORY_DATA_RECEIVED".equals(entry.receipt().state())||entry.receipt().partial())return null;
            return copy(entry.receipt(),true);
        }finally{lock.unlock();}
    }

    private static TrendlyneToolRequest request(Category category,String subject) {
        return switch(category) {
            case ENTITY_SEARCH -> TrendlyneToolRequest.searchEntities(subject);
            case PARAMETER_SEARCH -> TrendlyneToolRequest.searchParameters(subject);
            case OVERVIEW -> TrendlyneToolRequest.overview(subject,TrendlyneToolRequest.OverviewView.OVERVIEW);
            case TECHNICAL -> TrendlyneToolRequest.overview(subject,TrendlyneToolRequest.OverviewView.TECHNICAL);
            case NEWS -> TrendlyneToolRequest.overview(subject,TrendlyneToolRequest.OverviewView.NEWS);
            case EVENTS -> TrendlyneToolRequest.overview(subject,TrendlyneToolRequest.OverviewView.EVENTS);
            case SHAREHOLDING -> TrendlyneToolRequest.ownership(subject,TrendlyneToolRequest.OwnershipView.SHAREHOLDING);
            case INSIDER -> TrendlyneToolRequest.ownership(subject,TrendlyneToolRequest.OwnershipView.SAST);
            case BULK_BLOCK -> TrendlyneToolRequest.ownership(subject,TrendlyneToolRequest.OwnershipView.BULBLOCKDEAL);
            case DOCUMENTS -> TrendlyneToolRequest.documents(subject);
            case SEMANTIC_STOCKS -> TrendlyneToolRequest.semanticStocks(subject);
            case INDEX_UNDERLYING -> {
                if(!"NIFTY".equals(subject)) throw new IllegalArgumentException("Uncertified underlying");
                yield TrendlyneToolRequest.underlying(subject);
            }
            default -> throw new IllegalArgumentException("Unsupported research request");
        };
    }

    private static Receipt empty(Category category,String state) {
        return new Receipt(state,category,null,false,false,Map.of(),Map.of());
    }

    private static Receipt copy(Receipt receipt,boolean cached) {
        var tables=new LinkedHashMap<String,JsonNode>();
        receipt.tables().forEach((k,v)->tables.put(k,v.deepCopy()));
        return new Receipt(receipt.state(),receipt.category(),receipt.acquiredAt(),
            receipt.partial(),cached,receipt.sections(),Map.copyOf(tables));
    }
}
