package in.aitradingsystem.certification;

import static org.assertj.core.api.Assertions.*;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class IntradayStrategyEligibilityIT extends AbstractPostgresIT {
    @Autowired IntradayStrategyEligibilityService service;
    @Autowired IntradayStrategyEligibilityRepository repository;

    @Test void seedsScopeThenGatesExecutabilityOnCertification() {
        // Seeding is idempotent and matches the provisional denominator (135 in scope: 103 + 32).
        int seeded = service.seedFromClassification();
        assertThat(seeded).isEqualTo(135);
        var summary = service.summary();
        assertThat(summary.totalIntradayScope()).isEqualTo(135);
        assertThat(summary.dataFeasible()).isEqualTo(103);
        assertThat(summary.dataBlocked()).isEqualTo(32);
        assertThat(summary.certified()).isZero();

        // A known OHLCV intraday strategy is in scope, data-ready, and not yet executable.
        var sma = repository.find("strategy.STR-001").orElseThrow();
        assertThat(sma.intradayInScope()).isTrue();
        assertThat(sma.dataReadiness()).isEqualTo("READY");
        assertThat(sma.certificationStatus()).isEqualTo("NOT_EVALUATED");
        assertThat(service.executableForPaper("strategy.STR-001")).isFalse();

        // A strategy with no row is never executable (fail-closed).
        assertThat(service.executableForPaper("strategy.DOES-NOT-EXIST")).isFalse();

        // Certification PASS + paper readiness makes it paper-executable, not live.
        repository.recordEvaluation("strategy.STR-001", "p00-03.v1", "PASS", "PASS", "PASS",
            true, false, "", List.of("https://github.com/operationReact/AiTradingSystem/pull/1"));
        assertThat(service.executableForPaper("strategy.STR-001")).isTrue();
        assertThat(service.executableForLive("strategy.STR-001")).isFalse();
        assertThat(service.summary().certified()).isEqualTo(1);

        // Live readiness makes it live-executable.
        repository.recordEvaluation("strategy.STR-001", "p00-03.v1", "PASS", "PASS", "PASS",
            true, true, "", List.of());
        assertThat(service.executableForLive("strategy.STR-001")).isTrue();
    }

    @Test void readinessFlagsCannotBeSetWithoutaPass() {
        service.seedFromClassification();
        // DB CHECK: paper_ready requires certification PASS.
        assertThatThrownBy(() -> repository.recordEvaluation("strategy.STR-002", "p00-03.v1",
            "FAIL", "FAIL", "FAIL", true, false, "evaluation failed", List.of()))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(service.executableForPaper("strategy.STR-002")).isFalse();
    }
}
