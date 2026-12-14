package in.aitradingsystem.marketdata;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class MindResearchTelemetryTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final UUID run=UUID.randomUUID();
    private static MindResearchTelemetry.Stock stock(String state,int evaluations){
        return new MindResearchTelemetry.Stock(1,"TEST-EQ",state,evaluations,
                evaluations==100?75:0,null,"a".repeat(40),Instant.EPOCH);
    }
    @Test void countsOnlyPersistedCompletedEvaluationsAndDoesNotInventModelEvidence(){
        when(jdbc.query(contains("mind_history_extended_replay"),
                org.mockito.ArgumentMatchers.<RowMapper<MindResearchTelemetry.Stock>>any(),
                eq("owner"),eq(run))).thenReturn(List.of(stock("COMPLETE_UNCERTIFIED",100),
                    stock("RUNNING",0),stock("QUEUED",0),stock("FAILED",0),stock("INCOMPLETE_DATA",0)));
        var snapshot=MindResearchTelemetry.read(jdbc,"owner",run);
        assertEquals(5,snapshot.total());
        assertEquals(500,snapshot.targetEvaluations());
        assertEquals(100,snapshot.evaluations());
        assertEquals(1,snapshot.completed());
        assertEquals(1,snapshot.running());
        assertEquals(1,snapshot.queued());
        assertEquals(1,snapshot.incomplete());
        assertEquals(1,snapshot.failed());
        assertTrue(snapshot.stages().stream().anyMatch(s->s.key().equals("ML_TRAINING")
                &&s.state().equals("NO_RUNTIME_TELEMETRY")));
        assertTrue(snapshot.stages().stream().anyMatch(s->s.key().equals("PROMOTION")
                &&s.state().equals("NOT_AUTHORIZED")));
    }
    @Test void persistedReceiptSuppliesModelMetricsWithoutInventingMlTraining(){
        var model=new MindResearchTelemetry.ModelReceipt("REGIME_PROBABILITY_V1",
                "EXPLORATORY_RESEARCH_ONLY",Instant.EPOCH,"b".repeat(64),12,65646,64665,
                321,91,new BigDecimal("0.20486"),new BigDecimal("0.20459"),true);
        when(jdbc.query(contains("FROM mind_statistical_learning_receipt"),
                org.mockito.ArgumentMatchers.<RowMapper<MindResearchTelemetry.ModelReceipt>>any(),
                eq("owner"),eq(run))).thenReturn(List.of(model));
        var snapshot=MindResearchTelemetry.read(jdbc,"owner",run);
        assertEquals(List.of(model),snapshot.models());
        assertTrue(snapshot.stages().stream().anyMatch(s->s.key().equals("MATHEMATICAL_MODELS")
                &&s.state().equals("EVIDENCE_AVAILABLE")));
        assertTrue(snapshot.stages().stream().anyMatch(s->s.key().equals("ML_TRAINING")
                &&s.state().equals("NO_RUNTIME_TELEMETRY")));
        assertTrue(MindResearchTelemetry.read(jdbc,"other",run).models().isEmpty());
    }
    @Test void resultQueryBindsOwnerAndRunAndRequiresCompleteResult(){
        when(jdbc.query(contains("e.state='COMPLETE_UNCERTIFIED'"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
                eq("owner"),eq(run),eq(7L))).thenReturn(List.of("{\"status\":\"COMPLETE_UNCERTIFIED\"}"));
        assertTrue(MindResearchTelemetry.result(jdbc,"owner",run,7L).isPresent());
        assertTrue(MindResearchTelemetry.result(jdbc,"other",run,7L).isEmpty());
        assertTrue(MindResearchTelemetry.result(jdbc,"owner",null,7L).isEmpty());
        assertTrue(MindResearchTelemetry.result(jdbc,"owner",run,0L).isEmpty());
        verify(jdbc).query(contains("r.owner_subject=? AND e.run_id=? AND e.instrument_id=?"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(),eq("owner"),eq(run),eq(7L));
    }
}
