package in.aitradingsystem.tradingrooms;

import java.util.List;

/**
 * The option structures that match a completed-session market regime, exactly as the closed-session
 * preparation counts them. Display only: no price, expiry, contract or order is inferred.
 */
public final class MindOptionPreparedHypotheses {
    private MindOptionPreparedHypotheses() {}

    public static List<String> forRegime(String regime) {
        if (regime == null) return List.of();
        return MindOptionStrategyResearch.STRATEGIES.stream()
            .filter(id -> !MindOptionStrategyResearch.CONTEXT.contains(id))
            .filter(id -> !MindOptionIvRankExecution.ID.equals(id) && !MindOptionEventForward.ID.equals(id))
            .filter(id -> MindOptionStrategyResearch.matches(id, regime))
            .toList();
    }
}
