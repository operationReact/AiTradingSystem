package in.aitradingsystem.marketdata;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Small database-native learner, separate from the historical replay worker.
 * Reconciled outcomes only; one immutable exploratory receipt per private run.
 * Never fits on holdout outcomes and never authorizes capital.
 */
@Service
public class MindStatisticalLearningWorker {
    private final JdbcTemplate jdbc;
    private final MindHistoryIngestionService ingestion;
    private final String owner;
    private final String sql;

    public MindStatisticalLearningWorker(JdbcTemplate jdbc,MindHistoryIngestionService ingestion,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner) throws IOException {
        this.jdbc=jdbc;this.ingestion=ingestion;this.owner=owner;
        this.sql=new ClassPathResource("mind/regime_probability_receipt.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @Scheduled(initialDelay=60000,fixedDelay=60000)
    @Transactional(timeout=30)
    public void tick(){
        if(!ingestion.authorizes(owner))return;
        // The insert itself is atomic and idempotent, including concurrent restarts.
        // The existing 10-second SSE heartbeat observes committed receipts.
        jdbc.update(sql,owner);
    }
}
