package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.*;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CertificationJobServiceIT extends AbstractPostgresIT {
    @Autowired CertificationJobService jobs;
    @Autowired IntradayStrategyEligibilityService eligibility;

    @Test void unsupportedStrategyEvaluatesToBlockedAndUpdatesRegistry() {
        eligibility.seedFromClassification();
        String key = "cert-it-" + UUID.randomUUID();
        var refs = List.of(new CertificationJobService.StrategyRef("strategy.STR-001", "NOT_A_REAL_CODE"));
        UUID id = jobs.createJob(key, "p00-03.v1", "OWNER_PRIVATE_BROKER", "FIVE_MINUTE", 1,
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 28), 1, refs);
        // Idempotent: same key returns the same job.
        assertThat(jobs.createJob(key, "p00-03.v1", "OWNER_PRIVATE_BROKER", "FIVE_MINUTE", 1,
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 28), 1, refs)).isEqualTo(id);

        jobs.processPending(id);
        var job = jobs.getJob(id);
        assertThat(job.status()).isEqualTo("COMPLETED");
        var item = job.items().getFirst();
        assertThat(item.status()).isEqualTo("BLOCKED");
        // An unsupported strategy never ran -> evaluation FAILED, certification DATA_BLOCKED.
        assertThat(item.evaluationStatus()).isEqualTo("FAILED");
        assertThat(item.certificationStatus()).isEqualTo("DATA_BLOCKED");
        assertThat(item.failureCode()).isNotBlank();

        // The disposition is written through to the eligibility registry; never certified, never executable.
        var reg = eligibility.find("strategy.STR-001").orElseThrow();
        assertThat(reg.evaluationStatus()).isEqualTo("FAILED");
        assertThat(reg.certificationStatus()).isEqualTo("DATA_BLOCKED");
        assertThat(reg.paperReady()).isFalse();
        assertThat(eligibility.executableForPaper("strategy.STR-001")).isFalse();
    }

    @Test void cancelStopsPendingItems() {
        eligibility.seedFromClassification();
        String key = "cert-cancel-" + UUID.randomUUID();
        UUID id = jobs.createJob(key, "p00-03.v1", "OWNER_PRIVATE_BROKER", "FIVE_MINUTE", 1,
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 28), 1,
                List.of(new CertificationJobService.StrategyRef("strategy.STR-002", "NOT_A_REAL_CODE")));
        jobs.cancel(id);
        var job = jobs.getJob(id);
        assertThat(job.status()).isEqualTo("CANCELLED");
        assertThat(job.items().getFirst().status()).isEqualTo("CANCELLED");
        // Processing a cancelled job is a no-op.
        assertThat(jobs.processPending(id)).isZero();
    }
}
