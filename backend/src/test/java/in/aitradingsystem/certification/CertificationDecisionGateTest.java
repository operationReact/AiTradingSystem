package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import in.aitradingsystem.certification.CertificationDecisionGate.Input;
import in.aitradingsystem.certification.CertificationDecisionGate.Policy;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CertificationDecisionGateTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final Policy APPROVED = new Policy("APPROVED", true, "owner@example.test", 90);

    /** A fully-evidenced CERTIFIED request; individual tests break one thing at a time. */
    private Input complete() {
        return new Input("CERTIFIED", "p00-03.v1", true, false, "Evidence reviewed by owner",
                NOW.plusSeconds(3600L * 24 * 30), NOW, true, "COMPLETED", "READY", "p00-03.v1",
                "PASS", "PASS", List.of("backtest:11111111-1111-1111-1111-111111111111",
                        "walkforward:22222222-2222-2222-2222-222222222222"), APPROVED);
    }

    @Test void fullyEvidencedCertificationWithApprovedPolicyIsAccepted() {
        assertThat(CertificationDecisionGate.blockingReasons(complete())).isEmpty();
    }

    @Test void unknownStrategyIsRejected() {
        var in = new Input("CERTIFIED", "p00-03.v1", true, false, "r", NOW.plusSeconds(1000), NOW,
                false, null, null, null, null, null, List.of(), APPROVED);
        assertThat(CertificationDecisionGate.blockingReasons(in)).containsExactly("STRATEGY_NOT_IN_REGISTRY");
    }

    @Test void unsupportedDecisionIsRejected() {
        var in = withStatus(complete(), "PASS");
        assertThat(CertificationDecisionGate.blockingReasons(in)).containsExactly("UNSUPPORTED_DECISION");
    }

    @Test void policyNotApprovedBlocksCertification() {
        var in = withPolicy(complete(), new Policy("PROPOSED", true, "owner@example.test", 90));
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("POLICY_NOT_APPROVED");
    }

    @Test void missingPolicyBlocksCertification() {
        var in = withPolicy(complete(), null);
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("POLICY_NOT_FOUND");
    }

    @Test void approvedPolicyWithoutThresholdsCannotCertify() {
        var in = withPolicy(complete(), new Policy("APPROVED", false, "owner@example.test", 90));
        assertThat(CertificationDecisionGate.blockingReasons(in))
                .contains("ACCEPTANCE_THRESHOLDS_NOT_APPROVED");
    }

    @Test void incompleteEvaluationBlocksCertification() {
        var in = withEval(complete(), "RUNNING", "PASS", "PASS", List.of("backtest:x"));
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("EVALUATION_NOT_COMPLETED");
    }

    @Test void missingBacktestOrOutOfSampleEvidenceBlocksCertification() {
        assertThat(CertificationDecisionGate.blockingReasons(
                withEval(complete(), "COMPLETED", "FAIL", "PASS", List.of("backtest:x"))))
                .contains("BACKTEST_EVIDENCE_MISSING");
        assertThat(CertificationDecisionGate.blockingReasons(
                withEval(complete(), "COMPLETED", "PASS", "BLOCKED", List.of("backtest:x"))))
                .contains("OUT_OF_SAMPLE_EVIDENCE_MISSING");
    }

    @Test void reproducibleEvidenceReferenceIsRequired() {
        var in = withEval(complete(), "COMPLETED", "PASS", "PASS", List.of("note:only"));
        assertThat(CertificationDecisionGate.blockingReasons(in))
                .contains("REPRODUCIBLE_EVIDENCE_REFERENCE_MISSING");
        var malformed = withEval(complete(), "COMPLETED", "PASS", "PASS",
                List.of("backtest:not-a-uuid", "walkforward:22222222-2222-2222-2222-222222222222"));
        assertThat(CertificationDecisionGate.blockingReasons(malformed))
                .contains("REPRODUCIBLE_EVIDENCE_REFERENCE_MISSING");
        var missingWalkForward = withEval(complete(), "COMPLETED", "PASS", "PASS",
                List.of("backtest:11111111-1111-1111-1111-111111111111"));
        assertThat(CertificationDecisionGate.blockingReasons(missingWalkForward))
                .contains("REPRODUCIBLE_EVIDENCE_REFERENCE_MISSING");
    }

    @Test void policyVersionMismatchIsRejected() {
        var in = new Input("CERTIFIED", "p00-03.v2", true, false, "r", NOW.plusSeconds(1000), NOW,
                true, "COMPLETED", "READY", "p00-03.v1", "PASS", "PASS",
                List.of("backtest:x"), APPROVED);
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("POLICY_VERSION_MISMATCH");
    }

    @Test void dataBlockedStrategyIsNeverCertifiedEvenWithPaperNotRequested() {
        var in = new Input("CERTIFIED", "p00-03.v1", false, false, "r", NOW.plusSeconds(1000), NOW,
                true, "COMPLETED", "BLOCKED", "p00-03.v1", "PASS", "PASS",
                List.of("backtest:x"), APPROVED);
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("DATA_NOT_READY");
    }

    @Test void expiryIsRequiredAndBoundedByPolicy() {
        assertThat(CertificationDecisionGate.blockingReasons(withExpiry(complete(), null)))
                .contains("CERTIFICATION_EXPIRY_REQUIRED");
        assertThat(CertificationDecisionGate.blockingReasons(withExpiry(complete(), NOW.minusSeconds(1))))
                .contains("CERTIFICATION_EXPIRY_REQUIRED");
        assertThat(CertificationDecisionGate.blockingReasons(withExpiry(complete(), NOW.plusSeconds(3600L * 24 * 365))))
                .contains("EXPIRY_EXCEEDS_POLICY_MAXIMUM");
    }

    @Test void liveIsNeverGrantedByCertification() {
        var in = new Input("CERTIFIED", "p00-03.v1", true, true, "r", NOW.plusSeconds(1000), NOW,
                true, "COMPLETED", "READY", "p00-03.v1", "PASS", "PASS",
                List.of("backtest:x"), APPROVED);
        assertThat(CertificationDecisionGate.blockingReasons(in))
                .contains("LIVE_NOT_GRANTED_BY_CERTIFICATION");
    }

    @Test void rationaleIsRequiredForEveryDecision() {
        var in = new Input("REJECTED", "p00-03.v1", false, false, "  ", null, NOW, true,
                "COMPLETED", "READY", "p00-03.v1", "FAIL", "FAIL", List.of(), null);
        assertThat(CertificationDecisionGate.blockingReasons(in)).contains("RATIONALE_REQUIRED");
    }

    @Test void nonCertifyingDecisionNeedsNoEvidenceButStillNeedsRationale() {
        var in = new Input("REJECTED", "p00-03.v1", false, false, "Failed owner review", null, NOW,
                true, "COMPLETED", "READY", "p00-03.v1", "FAIL", "FAIL", List.of(), null);
        assertThat(CertificationDecisionGate.blockingReasons(in)).isEmpty();
    }

    private Input withStatus(Input b, String status) {
        return new Input(status, b.requestedPolicyVersion(), b.paperRequested(), b.liveRequested(),
                b.rationale(), b.expiresAt(), b.now(), b.rowExists(), b.evaluationStatus(),
                b.dataReadiness(), b.rowPolicyVersion(), b.backtestResult(), b.oosResult(),
                b.evidenceRefs(), b.policy());
    }
    private Input withPolicy(Input b, Policy p) {
        return new Input(b.requestedStatus(), b.requestedPolicyVersion(), b.paperRequested(), b.liveRequested(),
                b.rationale(), b.expiresAt(), b.now(), b.rowExists(), b.evaluationStatus(),
                b.dataReadiness(), b.rowPolicyVersion(), b.backtestResult(), b.oosResult(),
                b.evidenceRefs(), p);
    }
    private Input withEval(Input b, String ev, String bt, String oos, List<String> refs) {
        return new Input(b.requestedStatus(), b.requestedPolicyVersion(), b.paperRequested(), b.liveRequested(),
                b.rationale(), b.expiresAt(), b.now(), b.rowExists(), ev,
                b.dataReadiness(), b.rowPolicyVersion(), bt, oos, refs, b.policy());
    }
    private Input withExpiry(Input b, Instant exp) {
        return new Input(b.requestedStatus(), b.requestedPolicyVersion(), b.paperRequested(), b.liveRequested(),
                b.rationale(), exp, b.now(), b.rowExists(), b.evaluationStatus(),
                b.dataReadiness(), b.rowPolicyVersion(), b.backtestResult(), b.oosResult(),
                b.evidenceRefs(), b.policy());
    }
}
