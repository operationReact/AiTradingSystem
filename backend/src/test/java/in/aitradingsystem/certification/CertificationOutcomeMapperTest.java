package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CertificationOutcomeMapperTest {
    private static final int MIN = 60;

    @Test void backtestDidNotRunIsFailedEvaluationAndDataBlocked() {
        var o = CertificationOutcomeMapper.evaluate(false, "UNSUPPORTED_STRATEGY", 0, false, null, MIN);
        assertThat(o.evaluationStatus()).isEqualTo("FAILED");
        assertThat(o.certificationStatus()).isEqualTo("DATA_BLOCKED");
        assertThat(o.backtestResult()).isEqualTo("BLOCKED");
        assertThat(o.failureCode()).isEqualTo("UNSUPPORTED_STRATEGY");
    }

    @Test void insufficientCoverageIsCompletedButEvidenceInsufficient() {
        var o = CertificationOutcomeMapper.evaluate(true, null, 42, false, null, MIN);
        assertThat(o.evaluationStatus()).isEqualTo("COMPLETED");
        assertThat(o.certificationStatus()).isEqualTo("EVIDENCE_INSUFFICIENT");
        assertThat(o.backtestResult()).isEqualTo("PASS");
        assertThat(o.failureCode()).isEqualTo("COVERAGE_BELOW_MINIMUM_SESSIONS");
    }

    @Test void oosNotRunIsEvidenceInsufficient() {
        var o = CertificationOutcomeMapper.evaluate(true, null, 80, false, "INSUFFICIENT_HISTORY", MIN);
        assertThat(o.certificationStatus()).isEqualTo("EVIDENCE_INSUFFICIENT");
        assertThat(o.oosResult()).isEqualTo("BLOCKED");
        assertThat(o.failureCode()).isEqualTo("INSUFFICIENT_HISTORY");
    }

    @Test void fullyEvaluatedIsPolicyPendingNeverCertified() {
        var o = CertificationOutcomeMapper.evaluate(true, null, 80, true, null, MIN);
        assertThat(o.evaluationStatus()).isEqualTo("COMPLETED");
        assertThat(o.certificationStatus()).isEqualTo("POLICY_PENDING");
        assertThat(o.certificationStatus()).isNotEqualTo("CERTIFIED");
        assertThat(o.backtestResult()).isEqualTo("PASS");
        assertThat(o.oosResult()).isEqualTo("PASS");
        assertThat(o.failureCode()).isNull();
    }

    @Test void malformedUpstreamCodeFallsBackToStableToken() {
        var o = CertificationOutcomeMapper.evaluate(false, "bad code!", 0, false, null, MIN);
        assertThat(o.failureCode()).isEqualTo("BACKTEST_DID_NOT_RUN");
    }
}
