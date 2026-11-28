package in.aitradingsystem.mind.news;

import in.aitradingsystem.news.feature.NewsContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * MintTick Mind's grounded, read-only conclusion about analyzed news for one instrument at one
 * as-of instant.
 *
 * <p>This is the surface that connects the News Analyzer to MintTick Mind. It is deterministic and
 * derived entirely from the already-persisted {@link NewsContext}: Mind adds no new model call and
 * invents no facts. News is allowed to <em>drive the reasoning</em> — it can surface a stock and a
 * potential direction on its own ({@code NEWS_SURFACED_CANDIDATE}), and it can inform a stock a
 * strategy already selected ({@code STRATEGY_SELECTED}). It never changes the deterministic server
 * risk, authorization, source identity, expiry, freshness/divergence or idempotency gates, and it
 * never places, sizes or authorizes an order in PAPER or LIVE.
 */
public record MindNewsDecision(
    String contract,
    long instrumentId,
    String tradingSymbol,
    Instant asOf,

    /** NEWS_SURFACED_CANDIDATE (news alone) or STRATEGY_SELECTED (a strategy already chose the stock). */
    String usageMode,

    /** Underlying NewsContext status: NO_COVERAGE, NO_INCLUDED_EVIDENCE, INCLUDED_EVIDENCE, UNAVAILABLE. */
    String newsStatus,

    /** MATERIAL, MINOR or NONE. How much usable, directional news Mind actually has. */
    String impact,

    /** POSITIVE, NEGATIVE, NEUTRAL or UNCERTAIN. UNCERTAIN whenever direction cannot be trusted. */
    String direction,

    /** Confidence- and materiality-weighted net direction over INCLUDED items; null when none. */
    BigDecimal netDirection,

    /** NONE, LOW, MODERATE or HIGH. Confidence in the <em>evidence</em>, not a probability of profit. */
    String confidenceBand,

    /** 0-100 transparent blend of the drivers in {@link #confidenceDrivers}. Reported, not predictive. */
    int confidencePercent,

    /** The single headline freshness/quality state for the whole conclusion. */
    DataState dataState,

    /** True when an included item is inside its event blackout window; direction is then not trusted. */
    boolean blackout,

    int includedCount,
    int excludedCount,
    int freshCount,
    int agingCount,
    int conflictingCount,

    /** The strategy's own side in STRATEGY_SELECTED mode (+1 long, -1 short); null otherwise. */
    Integer strategyDirection,

    /** AGREES, CONFLICTS, NEUTRAL or INSUFFICIENT_EVIDENCE; null in NEWS_SURFACED_CANDIDATE mode. */
    String strategyAlignment,

    /** LONG, SHORT or NONE: the side news alone would surface; null in STRATEGY_SELECTED mode. */
    String candidateSide,

    ModeConclusion paper,
    ModeConclusion live,

    String headline,
    List<String> confidenceDrivers,
    List<NewsContext.Evidence> evidence,
    List<String> limitations) {

    public static final String CONTRACT = "mind.news-decision.v1";

    public static final String MODE_CANDIDATE = "NEWS_SURFACED_CANDIDATE";
    public static final String MODE_STRATEGY = "STRATEGY_SELECTED";

    /** One headline state answering "is this new, stale, conflicting or too uncertain?". */
    public enum DataState { FRESH, AGING, STALE, CONFLICTING, UNCERTAIN, NO_COVERAGE, UNAVAILABLE }

    /** What Mind concludes for one execution mode, and whether anything is authorized (always false). */
    public record ModeConclusion(
        String mode,
        boolean available,
        /** Advisory posture Mind takes toward a decision in this mode: SUPPORTS, CONFLICTS, NEUTRAL, INSUFFICIENT. */
        String posture,
        /** True only when this conclusion could ever authorize capital. Hardcoded false everywhere. */
        boolean authorizesOrder,
        String conclusion) {}
}
