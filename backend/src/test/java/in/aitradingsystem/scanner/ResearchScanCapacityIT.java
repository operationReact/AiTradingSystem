package in.aitradingsystem.scanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

class ResearchScanCapacityIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired ResearchScanRepository scans;

    private UUID runId;

    @AfterEach
    void cleanup() {
        if (runId != null) {
            jdbc.sql("DELETE FROM research_scan_run WHERE id=:id")
                .param("id", runId).update();
        }
    }

    @Test
    void recordsFullScheduledCohortAndStrategySetButRejectsUnboundedRequest() {
        runId = UUID.randomUUID();
        String strategySet = "SWING_V1,".repeat(100);
        scans.createRun(runId, "ONE_DAY", 1500, strategySet);

        var persisted = jdbc.sql("SELECT requested_limit,strategy_set FROM research_scan_run WHERE id=:id")
            .param("id", runId)
            .query((rs, row) -> new Object[] {rs.getInt(1), rs.getString(2)}).single();
        assertThat(persisted[0]).isEqualTo(1500);
        assertThat(persisted[1]).isEqualTo(strategySet);

        assertThatThrownBy(() -> scans.createRun(UUID.randomUUID(), "ONE_DAY", 10001, strategySet))
            .isInstanceOf(DataIntegrityViolationException.class);
    }
}
