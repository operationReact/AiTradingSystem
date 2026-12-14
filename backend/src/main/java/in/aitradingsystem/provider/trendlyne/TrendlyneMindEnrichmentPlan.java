package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a bounded personal research request plan from Mind's existing scan.
 * No provider calls, new scan, training, data retention or trade decisions.
 * Caller supplies explicitly resolved provider codes, metric tokens and current
 * authorized freshness evidence. A preview does not reserve a quota slot.
 */
public final class TrendlyneMindEnrichmentPlan {
    private TrendlyneMindEnrichmentPlan() {}
    public record FreshMetric(String stockCode, String parameter, Instant acquiredAt, Instant expiresAt) {}
    public record Preview(Instant asOf, Instant candleAt, int rosterSize, int candidateStocks,
            int mappedStocks, int unresolvedStocks, int reusedMetrics, long requiredCalls,
            long deferredCalls, List<TrendlyneRequestPlanner.Batch> batches) {}

    public static Preview preview(MindEnrichmentPriority.Snapshot snapshot,
            Map<Long,String> resolvedCodes, List<String> parameters,
            List<FreshMetric> freshness, TrendlyneRequestPlanner.Budget budget) {
        if (snapshot == null || resolvedCodes == null || parameters == null || freshness == null
                || budget == null || parameters.isEmpty() || parameters.size() > 50
                || resolvedCodes.size() > 1500 || freshness.size() > 75000)
            throw new IllegalArgumentException("Invalid enrichment plan input");
        var metrics = new LinkedHashSet<String>();
        for (String parameter : parameters) {
            requireIdentifier(parameter);
            metrics.add(parameter);
        }
        // Only point-in-time-valid, still-fresh receipt metadata can suppress a request.
        var freshByCode = new java.util.HashMap<String,Set<String>>();
        for (var value : freshness) {
            if (value == null) throw new IllegalArgumentException("Invalid freshness receipt");
            requireIdentifier(value.stockCode());
            requireIdentifier(value.parameter());
            if (value.acquiredAt() != null && value.expiresAt() != null
                    && !value.acquiredAt().isAfter(snapshot.asOf())
                    && value.expiresAt().isAfter(snapshot.asOf())
                    && value.acquiredAt().isBefore(value.expiresAt()))
                freshByCode.computeIfAbsent(value.stockCode(),k -> new HashSet<>()).add(value.parameter());
        }
        var seenCodes = new HashSet<String>();
        var groups = new LinkedHashMap<List<String>,List<String>>();
        int mapped = 0, unresolved = 0, reused = 0;
        // Do not infer a vendor code from the NSE symbol. Treat a duplicated
        // code mapping as unresolved instead of assigning evidence to two stocks.
        var codeCounts = new java.util.HashMap<String,Integer>();
        for (String code : resolvedCodes.values()) {
            requireIdentifier(code);
            codeCounts.merge(code,1,Integer::sum);
        }
        for (var candidate : snapshot.candidates()) {
            String code = resolvedCodes.get(candidate.instrumentId());
            if (code == null || codeCounts.getOrDefault(code,0) != 1) {
                unresolved++;
                continue;
            }
            if (!seenCodes.add(code)) continue;
            mapped++;
            var known = freshByCode.getOrDefault(code,Set.of());
            var missing = metrics.stream().filter(m -> !known.contains(m)).toList();
            reused += metrics.size()-missing.size();
            if (!missing.isEmpty()) groups.computeIfAbsent(missing,k -> new ArrayList<>()).add(code);
        }
        long required = 0;
        int remaining = budget.available();
        var batches = new ArrayList<TrendlyneRequestPlanner.Batch>();
        // Group order is stable by first occurrence in the existing priority snapshot.
        for (var group : groups.entrySet()) {
            var planned = TrendlyneRequestPlanner.plan(group.getValue(),group.getKey(),
                    new TrendlyneRequestPlanner.Budget(remaining,remaining,0));
            required += planned.totalRequired();
            batches.addAll(planned.batches());
            remaining -= planned.batches().size();
        }
        return new Preview(snapshot.asOf(),snapshot.candleAt(),snapshot.rosterSize(),
                snapshot.candidates().size(),mapped,unresolved,reused,required,
                required-batches.size(),List.copyOf(batches));
    }

    private static void requireIdentifier(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_.&-]{1,128}"))
            throw new IllegalArgumentException("Invalid resolved provider identifier");
    }
}
