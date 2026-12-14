package in.aitradingsystem.marketdata;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class MindStatisticalLearningWorkerTest {
    @Test void requiresOwnerAuthorizationBeforeCreatingReceipt() throws Exception {
        var jdbc=mock(JdbcTemplate.class);
        var ingestion=mock(MindHistoryIngestionService.class);
        var worker=new MindStatisticalLearningWorker(jdbc,ingestion,"owner");
        worker.tick();
        verifyNoInteractions(jdbc);
        when(ingestion.authorizes("owner")).thenReturn(true);
        worker.tick();
        verify(jdbc).update(contains("ON CONFLICT (run_id,model_key) DO NOTHING"),eq("owner"));
    }
}
