package in.aitradingsystem.mind;

import java.time.Instant;
import java.util.*;

/** MM-05.4: read-only feasibility overlay on frozen research ranks.
 * The caller must authenticate the account and provide independently verified
 * feasibility evidence from the risk layer. This class neither verifies broker
 * state nor reserves capital, and cannot authorize an order.
 */
public final class MindResearchSelection {
    private MindResearchSelection() {}
    public enum Mode { PAPER, LIVE }
    public record Scope(String ownerSubject, String accountId, Mode mode) {
        public Scope {
            if (ownerSubject == null || ownerSubject.isBlank() || accountId == null || accountId.isBlank())
                throw new IllegalArgumentException("Explicit account scope required");
            Objects.requireNonNull(mode);
        }
    }
    public enum Feasibility { FEASIBLE, INSUFFICIENT_FUNDS, UNSUPPORTED_PRODUCT,
        RISK_BLOCKED, LOW_LIQUIDITY, UNKNOWN }
    /** Evidence is bound to the complete opportunity, not merely a ticker or strategy ID. */
    public record Evidence(Scope scope, MindResearchOpportunity opportunity, Instant observedAt,
                           Instant validUntil, Feasibility feasibility) {
        public Evidence {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(opportunity);
            Objects.requireNonNull(observedAt);
            Objects.requireNonNull(validUntil);
            Objects.requireNonNull(feasibility);
            if (!validUntil.isAfter(observedAt))
                throw new IllegalArgumentException("Invalid evidence window");
        }
        boolean current(Instant at) {
            return !observedAt.isAfter(at) && at.isBefore(validUntil);
        }
    }
    public enum Reason { EXPIRED_OPPORTUNITY, MISSING_FEASIBILITY, AMBIGUOUS_FEASIBILITY,
        STALE_OR_FUTURE_FEASIBILITY, INSUFFICIENT_FUNDS, UNSUPPORTED_PRODUCT,
        RISK_BLOCKED, LOW_LIQUIDITY, UNKNOWN, LOWER_RANK_SAME_INSTRUMENT }
    public record Candidate(MindResearchOpportunityRanker.Ranked research, int feasibleRank) {}
    public record Rejection(MindResearchOpportunityRanker.Ranked research, Reason reason) {}
    public record Report(Instant asOf, List<Candidate> candidates, List<Rejection> rejected) {
        public Report {
            candidates = List.copyOf(candidates);
            rejected = List.copyOf(rejected);
        }
        public boolean canAuthorizeCapital() { return false; }
        public boolean orderDispatchAuthorized() { return false; }
    }
    private record Instrument(MindResearchOpportunityRanker.Group group, long id) {}

    /** Rerank within each original comparable group; do not compare groups.
     * Preserve development ranking and never re-rank on holdout returns.
     * Only the exact requested account/mode can contribute evidence.
     * A feasible preview is NOT a reservation or final account risk approval.
     */
    public static Report select(Instant cutoff, Scope scope,
            MindResearchOpportunityRanker.Report research, List<Evidence> evidence) {
        Objects.requireNonNull(cutoff);
        Objects.requireNonNull(scope);
        Objects.requireNonNull(research);
        if (cutoff.isBefore(research.asOf()) || evidence == null || evidence.size() > 4500
                || research.ranked().size() > 4500)
            throw new IllegalArgumentException("Bounded causal snapshot required");
        var index = new HashMap<MindResearchOpportunity, List<Evidence>>();
        for (var e : List.copyOf(evidence)) {
            if (scope.equals(e.scope()))
                index.computeIfAbsent(e.opportunity(), k -> new ArrayList<>()).add(e);
        }
        var counts = new HashMap<MindResearchOpportunityRanker.Group, Integer>();
        var selected = new HashSet<Instrument>();
        var candidates = new ArrayList<Candidate>();
        var rejected = new ArrayList<Rejection>();
        // Ranker already returns groups and ranks in deterministic order.
        for (var r : research.ranked()) {
            var o = r.opportunity();
            var matches = index.getOrDefault(o, List.of());
            Reason reason;
            if (!o.validAt(cutoff)) reason = Reason.EXPIRED_OPPORTUNITY;
            else if (matches.isEmpty()) reason = Reason.MISSING_FEASIBILITY;
            else if (matches.size() != 1) reason = Reason.AMBIGUOUS_FEASIBILITY;
            else if (!matches.getFirst().current(cutoff)) reason = Reason.STALE_OR_FUTURE_FEASIBILITY;
            else if (matches.getFirst().feasibility() != Feasibility.FEASIBLE)
                reason = Reason.valueOf(matches.getFirst().feasibility().name());
            else if (!selected.add(new Instrument(r.group(), o.instrumentId())))
                reason = Reason.LOWER_RANK_SAME_INSTRUMENT;
            else reason = null;
            if (reason != null) rejected.add(new Rejection(r, reason));
            else candidates.add(new Candidate(r, counts.merge(r.group(), 1, Integer::sum)));
        }
        return new Report(cutoff, candidates, rejected);
    }
}
