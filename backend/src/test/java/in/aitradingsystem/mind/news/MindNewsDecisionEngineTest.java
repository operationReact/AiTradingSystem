package in.aitradingsystem.mind.news;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.mind.news.MindNewsDecision.DataState;
import in.aitradingsystem.news.feature.NewsContext;
import in.aitradingsystem.news.feature.NewsFeaturePolicy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pure tests of the News Analyzer &rarr; MintTick Mind decision engine. They prove the mapping,
 * the two usage modes, the freshness/conflict state machine and the fail-closed guards. They assert
 * that no conclusion ever authorizes an order.
 */
class MindNewsDecisionEngineTest {
    private static final Instant AS_OF = Instant.parse("2026-11-24T10:00:00Z");

    private static NewsContext.Evidence evidence(boolean included, String freshness, String status,
            String confidence, String directionScore) {
        Instant published = AS_OF.minusSeconds(3600);
        return new NewsContext.Evidence(
            java.util.UUID.randomUUID().toString(), "ECONOMIC_TIMES", "Headline", "https://x/y",
            published, published, published.plusSeconds(86400), "INTRADAY", "POSITIVE",
            directionScore == null ? null : new BigDecimal(directionScore),
            confidence == null ? null : new BigDecimal(confidence),
            new BigDecimal("0.8"), "GEMINI", "gemini-2.5", "evidence text",
            status, included, "CORPORATE", freshness, null);
    }

    private static NewsContext ctx(String status, String netDirection, String direction, String uncertainty,
            int included, int excluded, boolean blackout, List<NewsContext.Evidence> evidence) {
        return new NewsContext(NewsFeaturePolicy.CONTRACT, 42L, "RELIANCE-EQ", AS_OF, status,
            netDirection == null ? null : new BigDecimal(netDirection), direction, uncertainty,
            included, excluded, evidence, NewsContext.LIMITATIONS, blackout, "LISTED_FNO", "RELIANCE");
    }

    @Test
    void candidateMode_materialPositiveFresh_surfacesLongCandidate() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.62", "POSITIVE", "LOW", 2, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.7"),
                    evidence(true, "FRESH", "INCLUDED", "0.70", "0.6")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, true);

        assertThat(d.usageMode()).isEqualTo(MindNewsDecision.MODE_CANDIDATE);
        assertThat(d.impact()).isEqualTo("MATERIAL");
        assertThat(d.direction()).isEqualTo("POSITIVE");
        assertThat(d.candidateSide()).isEqualTo("LONG");
        assertThat(d.strategyAlignment()).isNull();
        assertThat(d.dataState()).isEqualTo(DataState.FRESH);
        assertThat(d.confidenceBand()).isIn("MODERATE", "HIGH");
        assertThat(d.confidencePercent()).isGreaterThanOrEqualTo(MindNewsDecisionEngine.MODERATE_BAND);
        assertThat(d.paper().posture()).isEqualTo("SUPPORTS");
        assertThat(d.paper().authorizesOrder()).isFalse();
        assertThat(d.live().authorizesOrder()).isFalse();
        assertThat(d.contract()).isEqualTo("mind.news-decision.v1");
    }

    @Test
    void candidateMode_noCoverage_surfacesNothing() {
        NewsContext c = ctx(NewsContext.STATUS_NO_COVERAGE, null, "UNKNOWN", "UNKNOWN", 0, 0, false, List.of());

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.impact()).isEqualTo("NONE");
        assertThat(d.direction()).isEqualTo("UNCERTAIN");
        assertThat(d.candidateSide()).isEqualTo("NONE");
        assertThat(d.dataState()).isEqualTo(DataState.NO_COVERAGE);
        assertThat(d.confidencePercent()).isZero();
        assertThat(d.confidenceBand()).isEqualTo("NONE");
        assertThat(d.paper().posture()).isEqualTo("INSUFFICIENT");
    }

    @Test
    void strategyMode_newsAgrees_supports() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.55", "POSITIVE", "LOW", 2, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.6"),
                    evidence(true, "FRESH", "INCLUDED", "0.75", "0.5")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, 1, false);

        assertThat(d.usageMode()).isEqualTo(MindNewsDecision.MODE_STRATEGY);
        assertThat(d.strategyDirection()).isEqualTo(1);
        assertThat(d.strategyAlignment()).isEqualTo("AGREES");
        assertThat(d.candidateSide()).isNull();
        assertThat(d.paper().posture()).isEqualTo("SUPPORTS");
    }

    @Test
    void strategyMode_newsConflicts_flagsCaution() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "-0.5", "NEGATIVE", "LOW", 1, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "-0.5")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, 1, false);

        assertThat(d.strategyAlignment()).isEqualTo("CONFLICTS");
        assertThat(d.paper().posture()).isEqualTo("CONFLICTS");
        assertThat(d.paper().conclusion()).contains("conflicts");
    }

    @Test
    void strategyMode_noIncludedEvidence_insufficient() {
        NewsContext c = ctx(NewsContext.STATUS_NO_INCLUDED_EVIDENCE, null, "UNKNOWN", "HIGH", 0, 3, false,
            List.of(evidence(false, "UNKNOWN", "EXCLUDED_LOW_CONFIDENCE", "0.30", "0.1")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, -1, false);

        assertThat(d.strategyAlignment()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(d.dataState()).isEqualTo(DataState.UNCERTAIN);
        assertThat(d.impact()).isEqualTo("NONE");
    }

    @Test
    void blackout_directionNotTrusted_stateConflicting_confidenceReduced() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.8", "POSITIVE", "LOW", 1, 0, true,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.90", "0.8")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.blackout()).isTrue();
        assertThat(d.direction()).isEqualTo("UNCERTAIN");
        assertThat(d.dataState()).isEqualTo(DataState.CONFLICTING);
        assertThat(d.candidateSide()).isEqualTo("NONE");
        assertThat(d.confidencePercent()).isLessThan(MindNewsDecisionEngine.MODERATE_BAND);
        assertThat(d.confidenceDrivers()).anyMatch(s -> s.contains("blackout"));
    }

    @Test
    void allIncludedAging_stateStale() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.5", "POSITIVE", "LOW", 2, 0, false,
            List.of(evidence(true, "AGING", "INCLUDED", "0.80", "0.5"),
                    evidence(true, "AGING", "INCLUDED", "0.70", "0.5")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.dataState()).isEqualTo(DataState.STALE);
        assertThat(d.agingCount()).isEqualTo(2);
        assertThat(d.freshCount()).isZero();
        assertThat(d.paper().conclusion()).contains("stale");
    }

    @Test
    void conflictingExcludedItems_stateConflicting() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.5", "POSITIVE", "MEDIUM", 1, 1, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.5"),
                    evidence(false, "UNKNOWN", "EXCLUDED_UNCERTAIN", "0.60", "0.4")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.conflictingCount()).isEqualTo(1);
        assertThat(d.dataState()).isEqualTo(DataState.CONFLICTING);
    }

    @Test
    void unavailable_failsClosed() {
        NewsContext c = NewsContext.unavailable(42L, "RELIANCE-EQ", AS_OF);

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, 1, true);

        assertThat(d.dataState()).isEqualTo(DataState.UNAVAILABLE);
        assertThat(d.direction()).isEqualTo("UNCERTAIN");
        assertThat(d.confidencePercent()).isZero();
        assertThat(d.strategyAlignment()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(d.paper().authorizesOrder()).isFalse();
        assertThat(d.live().authorizesOrder()).isFalse();
    }

    @Test
    void liveUnavailable_reportedButNeverAuthorizes() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.6", "POSITIVE", "LOW", 2, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.6"),
                    evidence(true, "FRESH", "INCLUDED", "0.70", "0.6")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.live().available()).isFalse();
        assertThat(d.live().authorizesOrder()).isFalse();
        assertThat(d.live().conclusion()).contains("LIVE");
        assertThat(d.paper().available()).isTrue();
    }

    @Test
    void neutralDirection_minorImpact_noCandidate() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.05", "NEUTRAL", "LOW", 2, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.05"),
                    evidence(true, "FRESH", "INCLUDED", "0.70", "0.05")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, null, false);

        assertThat(d.impact()).isEqualTo("MINOR");
        assertThat(d.candidateSide()).isEqualTo("NONE");
        assertThat(d.confidencePercent()).isLessThanOrEqualTo(40);
    }

    @Test
    void strategyDirectionNormalizedBySign() {
        NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.5", "POSITIVE", "LOW", 1, 0, false,
            List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.5")));

        MindNewsDecision d = MindNewsDecisionEngine.decide(c, 5, false);

        assertThat(d.strategyDirection()).isEqualTo(1);
        assertThat(d.strategyAlignment()).isEqualTo("AGREES");
    }

    @Test
    void everyConclusionIsAdvisory() {
        for (Integer strat : new Integer[] {null, 1, -1}) {
            NewsContext c = ctx(NewsContext.STATUS_INCLUDED_EVIDENCE, "0.6", "POSITIVE", "LOW", 2, 0, false,
                List.of(evidence(true, "FRESH", "INCLUDED", "0.80", "0.6"),
                        evidence(true, "FRESH", "INCLUDED", "0.70", "0.6")));
            MindNewsDecision d = MindNewsDecisionEngine.decide(c, strat, true);
            assertThat(d.paper().authorizesOrder()).isFalse();
            assertThat(d.live().authorizesOrder()).isFalse();
            assertThat(d.limitations()).anyMatch(s -> s.toLowerCase().contains("no order"));
        }
    }
}
