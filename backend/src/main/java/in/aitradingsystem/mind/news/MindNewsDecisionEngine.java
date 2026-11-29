package in.aitradingsystem.mind.news;

import in.aitradingsystem.mind.news.MindNewsDecision.DataState;
import in.aitradingsystem.mind.news.MindNewsDecision.ModeConclusion;
import in.aitradingsystem.news.feature.NewsContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure, side-effect-free translation of an as-of {@link NewsContext} into a {@link MindNewsDecision}.
 *
 * <p>Every number and label is derived from the context that is already persisted and rights-checked.
 * The engine performs no I/O, calls no model and places no order. It is deterministic, so the same
 * context always yields the same conclusion, which is what makes the result auditable.
 *
 * <p>Design intent: news may itself surface a stock and a potential direction, and it may inform a
 * stock a strategy already picked. In both cases the conclusion is advisory research context. It does
 * not change candidacy, score, risk, sizing, authorization or order placement in PAPER or LIVE.
 */
public final class MindNewsDecisionEngine {

    /** Confidence band cut-offs on the 0-100 reported scale. */
    static final int HIGH_BAND = 70;
    static final int MODERATE_BAND = 45;

    private MindNewsDecisionEngine() {}

    /**
     * @param context         as-of news context for the instrument (never null)
     * @param strategyDirection the strategy's own side (+1 long, -1 short) when a strategy already
     *                          selected the stock; {@code null} means news alone is being asked to
     *                          surface a candidate
     * @param liveAvailable   whether a LIVE conclusion can be offered to this owner right now; the
     *                          conclusion is advisory either way and never authorizes capital
     */
    public static MindNewsDecision decide(NewsContext context, Integer strategyDirection, boolean liveAvailable) {
        if (context == null) throw new IllegalArgumentException("news context is required");
        boolean candidateMode = strategyDirection == null;
        int strat = candidateMode ? 0 : Integer.signum(strategyDirection);

        boolean unavailable = NewsContext.STATUS_UNAVAILABLE.equals(context.status());
        boolean blackout = context.blackout();
        int included = Math.max(0, context.includedCount());
        int excluded = Math.max(0, context.excludedCount());

        // Freshness and conflict are counted over the evidence actually attached to the context.
        int fresh = 0;
        int aging = 0;
        int conflicting = 0;
        List<BigDecimal> includedConfidence = new ArrayList<>();
        for (NewsContext.Evidence e : context.evidence()) {
            if ("EXCLUDED_UNCERTAIN".equals(e.status())) conflicting++;
            if (!e.included()) continue;
            if ("FRESH".equals(e.freshness())) fresh++;
            else if ("AGING".equals(e.freshness())) aging++;
            if (e.confidence() != null) includedConfidence.add(e.confidence());
        }

        String direction = resolveDirection(context, unavailable, blackout);
        BigDecimal net = (unavailable) ? null : context.netDirection();

        String impact = included == 0 ? "NONE"
            : ("POSITIVE".equals(direction) || "NEGATIVE".equals(direction)) ? "MATERIAL" : "MINOR";

        List<String> drivers = new ArrayList<>();
        int confidence = confidencePercent(context, direction, blackout, included,
            fresh, aging, conflicting, includedConfidence, unavailable, drivers);
        String band = confidence <= 0 ? "NONE" : confidence >= HIGH_BAND ? "HIGH"
            : confidence >= MODERATE_BAND ? "MODERATE" : "LOW";

        DataState dataState = dataState(context, unavailable, blackout, included, fresh, aging,
            conflicting, direction);

        String alignment = candidateMode ? null : alignment(direction, net, strat, included);
        String candidateSide = candidateMode ? candidateSide(direction, impact) : null;

        ModeConclusion paper = conclusion("PAPER", true, candidateMode, direction, impact, dataState,
            alignment, candidateSide, context.tradingSymbol());
        ModeConclusion live = conclusion("LIVE", liveAvailable, candidateMode, direction, impact,
            dataState, alignment, candidateSide, context.tradingSymbol());

        String headline = headline(candidateMode, direction, impact, band, dataState, alignment,
            candidateSide, context.tradingSymbol());

        return new MindNewsDecision(
            MindNewsDecision.CONTRACT, context.instrumentId(), context.tradingSymbol(), context.asOf(),
            candidateMode ? MindNewsDecision.MODE_CANDIDATE : MindNewsDecision.MODE_STRATEGY,
            context.status(), impact, direction, net, band, confidence, dataState, blackout,
            included, excluded, fresh, aging, conflicting,
            candidateMode ? null : strat, alignment, candidateSide,
            paper, live, headline, List.copyOf(drivers), context.evidence(), limitations(candidateMode));
    }

    /** Direction is never trusted when the lookup failed or an included item is inside its blackout. */
    private static String resolveDirection(NewsContext c, boolean unavailable, boolean blackout) {
        if (unavailable || blackout) return "UNCERTAIN";
        return switch (c.direction() == null ? "UNKNOWN" : c.direction()) {
            case "POSITIVE", "NEGATIVE", "NEUTRAL" -> c.direction();
            default -> "UNCERTAIN";
        };
    }

    /**
     * Transparent 0-100 confidence in the evidence. It starts from the mean confidence of the
     * included items (or the aggregate uncertainty when no per-item confidence is attached) and is
     * reduced by every condition that should make Mind less sure. It is not a probability of profit;
     * {@code drivers} records each applied factor so the number can be audited.
     */
    private static int confidencePercent(NewsContext c, String direction, boolean blackout, int included,
            int fresh, int aging, int conflicting, List<BigDecimal> includedConfidence,
            boolean unavailable, List<String> drivers) {
        if (unavailable) { drivers.add("News lookup unavailable"); return 0; }
        if (included == 0) {
            drivers.add("No included evidence at this cutoff");
            return 0;
        }
        double base;
        if (!includedConfidence.isEmpty()) {
            BigDecimal sum = includedConfidence.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            base = sum.divide(BigDecimal.valueOf(includedConfidence.size()), 4, RoundingMode.HALF_UP)
                .doubleValue() * 100.0;
            drivers.add("Mean analyst confidence of " + includedConfidence.size()
                + " included item(s): " + Math.round(base) + "%");
        } else {
            base = switch (c.uncertainty() == null ? "UNKNOWN" : c.uncertainty()) {
                case "LOW" -> 65; case "MEDIUM" -> 45; default -> 30;
            };
            drivers.add("Derived from aggregate uncertainty " + c.uncertainty() + ": " + Math.round(base) + "%");
        }
        double score = base;

        String uncertainty = c.uncertainty() == null ? "UNKNOWN" : c.uncertainty();
        if ("HIGH".equals(uncertainty)) { score = Math.min(score, 25); drivers.add("Capped at 25%: aggregate uncertainty HIGH"); }
        else if ("MEDIUM".equals(uncertainty)) { score = Math.min(score, 55); drivers.add("Capped at 55%: aggregate uncertainty MEDIUM"); }

        if ("NEUTRAL".equals(direction) || "UNCERTAIN".equals(direction)) {
            score = Math.min(score, 40);
            drivers.add("Capped at 40%: direction is " + direction);
        }
        if (blackout) { score *= 0.4; drivers.add("x0.40: inside an event blackout window"); }
        if (included == 1) { score *= 0.8; drivers.add("x0.80: a single included source"); }
        if (aging > fresh && aging > 0) { score *= 0.8; drivers.add("x0.80: most included evidence is aging"); }
        if (conflicting > 0) { score *= 0.75; drivers.add("x0.75: " + conflicting + " conflicting/ambiguous item(s) excluded"); }

        int result = (int) Math.round(Math.max(0, Math.min(100, score)));
        return result;
    }

    private static DataState dataState(NewsContext c, boolean unavailable, boolean blackout, int included,
            int fresh, int aging, int conflicting, String direction) {
        if (unavailable) return DataState.UNAVAILABLE;
        if (included == 0 && NewsContext.STATUS_NO_COVERAGE.equals(c.status())) return DataState.NO_COVERAGE;
        boolean uncertaintyHigh = "HIGH".equals(c.uncertainty());
        if (blackout || (conflicting > 0 && included > 0) || (uncertaintyHigh && included > 0)) {
            return DataState.CONFLICTING;
        }
        if (included == 0 || "UNCERTAIN".equals(direction)) return DataState.UNCERTAIN;
        if (fresh == 0 && aging > 0) return DataState.STALE;
        if (aging > 0) return DataState.AGING;
        return DataState.FRESH;
    }

    private static String alignment(String direction, BigDecimal net, int strat, int included) {
        if (included == 0 || "UNCERTAIN".equals(direction) || net == null) return "INSUFFICIENT_EVIDENCE";
        if ("NEUTRAL".equals(direction)) return "NEUTRAL";
        int newsSign = net.signum();
        if (newsSign == 0) return "NEUTRAL";
        return newsSign == strat ? "AGREES" : "CONFLICTS";
    }

    private static String candidateSide(String direction, String impact) {
        if (!"MATERIAL".equals(impact)) return "NONE";
        return switch (direction) { case "POSITIVE" -> "LONG"; case "NEGATIVE" -> "SHORT"; default -> "NONE"; };
    }

    private static ModeConclusion conclusion(String mode, boolean available, boolean candidateMode,
            String direction, String impact, DataState dataState, String alignment, String candidateSide,
            String symbol) {
        boolean live = "LIVE".equals(mode);
        if (!available) {
            return new ModeConclusion(mode, false, "INSUFFICIENT", false,
                "LIVE conclusions are not available for this account/instrument. News never activates LIVE.");
        }
        String posture;
        String body;
        if (candidateMode) {
            posture = switch (impact) {
                case "MATERIAL" -> ("LONG".equals(candidateSide) || "SHORT".equals(candidateSide)) ? "SUPPORTS" : "NEUTRAL";
                case "NONE" -> "INSUFFICIENT";
                default -> "NEUTRAL";
            };
            body = switch (posture) {
                case "SUPPORTS" -> "News alone surfaces " + symbol + " with a " + candidateSide
                    + " lean. Mind offers this as a research candidate only.";
                case "NEUTRAL" -> "News mentions " + symbol + " but gives no trusted direction. Not a candidate on news alone.";
                default -> "No usable news for " + symbol + " at this cutoff. News surfaces no candidate.";
            };
        } else {
            posture = switch (alignment == null ? "INSUFFICIENT_EVIDENCE" : alignment) {
                case "AGREES" -> "SUPPORTS"; case "CONFLICTS" -> "CONFLICTS";
                case "NEUTRAL" -> "NEUTRAL"; default -> "INSUFFICIENT";
            };
            body = switch (posture) {
                case "SUPPORTS" -> "News agrees with the strategy's selected side on " + symbol + "; it adds supporting context.";
                case "CONFLICTS" -> "News conflicts with the strategy's selected side on " + symbol + "; treat the signal with added caution.";
                case "NEUTRAL" -> "News on " + symbol + " is directionally neutral; it neither supports nor opposes the strategy.";
                default -> "News on " + symbol + " is insufficient or too uncertain to inform the strategy.";
            };
        }
        if (dataState == DataState.STALE) body += " Evidence is stale (aging within its validity window).";
        if (dataState == DataState.CONFLICTING) body += " Evidence is conflicting or inside a blackout; direction is not trusted.";
        String guard = live
            ? " LIVE activation, order authorization, sizing and per-order confirmation remain separately gated; this does not authorize capital."
            : " The PAPER cycle's deterministic risk, freshness and divergence gates remain authoritative; this does not place or size an order.";
        return new ModeConclusion(mode, true, posture, false, body + guard);
    }

    private static String headline(boolean candidateMode, String direction, String impact, String band,
            DataState dataState, String alignment, String candidateSide, String symbol) {
        String freshness = switch (dataState) {
            case FRESH -> "fresh"; case AGING -> "aging"; case STALE -> "stale";
            case CONFLICTING -> "conflicting"; case UNCERTAIN -> "too uncertain to rely on";
            case NO_COVERAGE -> "no coverage"; case UNAVAILABLE -> "unavailable";
        };
        if (dataState == DataState.NO_COVERAGE) return "No analyzed news for " + symbol + " at this cutoff.";
        if (dataState == DataState.UNAVAILABLE) return "News evidence for " + symbol + " is unavailable.";
        if (candidateMode) {
            if ("MATERIAL".equals(impact) && !"NONE".equals(candidateSide)) {
                return "Material " + direction.toLowerCase() + " news (" + band + " confidence) surfaces a "
                    + candidateSide + " view on " + symbol + "; evidence is " + freshness + ".";
            }
            return "News on " + symbol + " is " + freshness + " and surfaces no directional candidate.";
        }
        String a = switch (alignment == null ? "INSUFFICIENT_EVIDENCE" : alignment) {
            case "AGREES" -> "agrees with"; case "CONFLICTS" -> "conflicts with";
            case "NEUTRAL" -> "is neutral on"; default -> "cannot yet inform";
        };
        return "News " + a + " the strategy on " + symbol + " (" + band + " confidence); evidence is " + freshness + ".";
    }

    private static List<String> limitations(boolean candidateMode) {
        List<String> l = new ArrayList<>(List.of(
            "Deterministic read-only research. Derived from already-analyzed, rights-checked news; no new model call.",
            "Direction is evidence direction, not a price or return forecast. Confidence is confidence in the evidence, not a probability of profit.",
            "Does not change candidacy, score, risk, sizing, authorization or order placement in PAPER or LIVE.",
            "No order is placed, sized, submitted, retried or authorized by this conclusion."));
        if (candidateMode) {
            l.add("A news-surfaced candidate is a research starting point only; a real PAPER/LIVE decision still runs every deterministic gate.");
        }
        return List.copyOf(l);
    }
}
