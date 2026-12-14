package in.aitradingsystem.scanner;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Platform-wide, provider-neutral enrichment priorities from existing live research.
 * Never runs another scan, accesses a vendor, or changes the strategy/risk decision.
 * Only the latest completed bar can nominate a stock; missing/stale data is counted
 * separately. Provider-specific batching, freshness and quota enforcement are downstream.
 */
public final class MindEnrichmentPriority {
    private MindEnrichmentPriority() {}
    public record Candidate(long instrumentId, String symbol, long observations) {}
    public record Snapshot(Instant asOf, Instant candleAt, int rosterSize,
            int freshStocks, int staleOrMissingStocks, int eligibleStocks,
            int deferredStocks, List<Candidate> candidates) {}

    public static Snapshot select(Instant asOf, Instant candleAt, Map<Long,String> roster,
            Map<Long,MindLiveRuntime.RuleBatch> research, int limit) {
        if (asOf == null || roster == null || research == null || limit < 1 || limit > 1500)
            throw new IllegalArgumentException("Invalid enrichment request");
        int fresh = 0;
        var candidates = new ArrayList<Candidate>();
        for (var stock : roster.entrySet()) {
            var batch = research.get(stock.getKey());
            if (candleAt == null || batch == null || !candleAt.equals(batch.candleAt())) continue;
            fresh++;
            long observations = batch.rules().stream()
                .filter(r -> "OBSERVATION".equals(r.outcome()))
                .map(r -> r.strategyId()+":"+r.direction()).distinct().count();
            if (observations > 0)
                candidates.add(new Candidate(stock.getKey(), stock.getValue(), observations));
        }
        candidates.sort(Comparator.comparingLong(Candidate::observations).reversed()
                .thenComparing(Candidate::symbol).thenComparingLong(Candidate::instrumentId));
        return new Snapshot(asOf,candleAt,roster.size(),fresh,roster.size()-fresh,
                candidates.size(),Math.max(0,candidates.size()-limit),
                List.copyOf(candidates.subList(0,Math.min(limit,candidates.size()))));
    }
}
