package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;

/**
 * Explicit operator research against the existing Mind candidate snapshot.
 * At most one quota-reserved batch per invocation. Does not start a new scan,
 * schedule requests, persist provider data, or influence trading decisions.
 * Acquisition time is not the provider's market-data timestamp.
 */
@Service
public final class TrendlyneMindResearchService {
    public record Observation(String stockCode, String parameter, BigDecimal value) {}
    public record Receipt(String state, Instant acquiredAt, int candidateStocks,
            int mappedStocks, long requiredCalls, List<Observation> observations,
            int requestedObservations, int missingObservations, long deferredCalls) {
        public Receipt { observations=List.copyOf(observations); }
    }
    private record Recent(String plan, TrendlyneRequestPlanner.Batch batch, Instant attemptedAt, Receipt receipt) {}
    private static final Duration REUSE_WINDOW = Duration.ofMinutes(5);
    private final TrendlynePersonalQuotaGateway gateway;
    private final ReentrantLock lock = new ReentrantLock();
    private Recent recent;
    private long reusedBatches, deferredRecentAttempts, providerAttempts;
    public record ReuseMetrics(long reusedBatches,long deferredRecentAttempts,long providerAttempts,
            Instant lastAttemptAt,Instant lastAcquiredAt,String scope){}
    /** Process-local counters, with no provider request or raw observations. */
    public ReuseMetrics reuseMetrics(){
        if(!lock.tryLock())return null;
        try{
            return new ReuseMetrics(reusedBatches,deferredRecentAttempts,providerAttempts,
                recent==null?null:recent.attemptedAt(),
                recent==null?null:recent.receipt().acquiredAt(),"PROCESS_LIFETIME");
        }finally{lock.unlock();}
    }

    public TrendlyneMindResearchService(TrendlynePersonalQuotaGateway gateway) {
        this.gateway = gateway;
    }

    public Receipt research(MindEnrichmentPriority.Snapshot snapshot,
            Map<Long,String> resolvedCodes, List<String> parameters) {
        return researchInternal(snapshot,resolvedCodes,parameters,false);
    }

    /** Only the automatic worker calls this after its explicit opt-in, fresh-bar,
     * canonical identity and source-use checks. The real quota-reserved batch
     * doubles as a connectivity check; no separate paid probe is necessary.
     * Not exposed as an API or an authorization bypass. */
    Receipt researchVerifiedCandidates(MindEnrichmentPriority.Snapshot snapshot,
            Map<Long,String> resolvedCodes,List<String> parameters) {
        return researchInternal(snapshot,resolvedCodes,parameters,true);
    }

    private Receipt researchInternal(MindEnrichmentPriority.Snapshot snapshot,
            Map<Long,String> resolvedCodes,List<String> parameters,boolean verifiedCandidates) {
        // No externally supplied quota or freshness evidence can authorize a call.
        var preview = TrendlyneMindEnrichmentPlan.preview(snapshot,resolvedCodes,parameters,
                List.of(),new TrendlyneRequestPlanner.Budget(1,1,0));
        if (preview.batches().isEmpty()) return empty("NO_MAPPED_BATCH",preview);
        if (!lock.tryLock()) return empty("IN_PROGRESS",preview);
        try {
            var status = gateway.status();
            if (!status.enabled() || status.remainingLocalCalls() == null)
                return empty(status.state(),preview);
            var batch = preview.batches().get(0);
            var now = Instant.now();
            if (recent != null && now.isBefore(recent.attemptedAt().plus(REUSE_WINDOW))) {
                // Reuse a verified recent batch for identical or fully covered subset
                // requests. Never invent a missing observation or extend the TTL.
                // Preserve the existing cooldown on misses and ambiguous failures.
                if (status.providerConnectivityVerified()
                        && java.util.Objects.equals(recent.plan(),status.plan())
                        && "NORMALIZED".equals(recent.receipt().state())) {
                    var values = reusableObservations(recent,batch);
                    if (!values.isEmpty()){
                        reusedBatches++;
                        return receipt("REUSED",recent.receipt().acquiredAt(),preview,values);
                    }
                }
                deferredRecentAttempts++;
                return empty("RECENT_ATTEMPT",preview);
            }
            if (status.remainingLocalCalls() <= 0) return empty("QUOTA_EXHAUSTED",preview);
            if (!status.providerConnectivityVerified() && !verifiedCandidates) return empty("CONNECTIVITY_UNVERIFIED",preview);
            providerAttempts++;
            var outcome = gateway.execute(TrendlyneToolRequest.stockValues(batch.stocks(),batch.parameters()));
            Receipt receipt;
            if (outcome.state() != TrendlynePersonalQuotaGateway.State.RECEIVED) {
                receipt = empty(outcome.state().name(),preview);
            } else {
                try {
                    var values = TrendlyneNumericBatch.normalize(
                        TrendlyneAcceptanceEvidence.payload(outcome.data()),batch).stream()
                        .map(v -> new Observation(v.stockCode(),v.parameter(),v.value())).toList();
                    receipt = values.isEmpty() ? empty("RESPONSE_UNVERIFIED",preview)
                        : receipt("NORMALIZED",Instant.now(),preview,values);
                } catch (RuntimeException ex) {
                    receipt = empty("RESPONSE_UNVERIFIED",preview);
                }
            }
            if(verifiedCandidates && "NORMALIZED".equals(receipt.state()))
                gateway.recordNormalizedBatchAcceptance();
            recent = new Recent(status.plan(),batch,Instant.now(),receipt);
            return receipt;
        } finally { lock.unlock(); }
    }

    private static List<Observation> reusableObservations(Recent recent,
            TrendlyneRequestPlanner.Batch requested) {
        if (recent.batch().equals(requested)) return recent.receipt().observations();
        if (!recent.batch().stocks().containsAll(requested.stocks())
                || !recent.batch().parameters().containsAll(requested.parameters())) return List.of();
        var observations = recent.receipt().observations();
        var result = new java.util.ArrayList<Observation>();
        for (String stock : new java.util.LinkedHashSet<>(requested.stocks())) {
            for (String parameter : new java.util.LinkedHashSet<>(requested.parameters())) {
                var matches = observations.stream().filter(o -> stock.equals(o.stockCode())
                    && parameter.equals(o.parameter())).toList();
                if (matches.size()!=1) return List.of();
                result.add(matches.get(0));
            }
        }
        return List.copyOf(result);
    }

    private static Receipt empty(String state, TrendlyneMindEnrichmentPlan.Preview preview) {
        return receipt(state,null,preview,List.of());
    }

    private static Receipt receipt(String state,Instant acquiredAt,TrendlyneMindEnrichmentPlan.Preview preview,
            List<Observation> observations) {
        // Coverage is for the selected batch only, not the whole roster or all planned calls.
        // Acquisition time is still not a provider market-data timestamp.
        int requested=preview.batches().isEmpty()?0:
            preview.batches().getFirst().stocks().size()*preview.batches().getFirst().parameters().size();
        if(observations.size()>requested)throw new IllegalStateException("Unexpected normalized coverage");
        long deferred=Math.max(0,preview.requiredCalls()-(acquiredAt==null?0:1));
        return new Receipt(state,acquiredAt,preview.candidateStocks(),preview.mappedStocks(),
            preview.requiredCalls(),observations,requested,requested-observations.size(),deferred);
    }
}
