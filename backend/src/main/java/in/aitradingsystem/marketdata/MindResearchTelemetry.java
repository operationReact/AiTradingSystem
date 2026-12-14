package in.aitradingsystem.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only projections for the existing owner-authorized Mind stream. */
public final class MindResearchTelemetry {
    private MindResearchTelemetry(){}
    public record Stock(long instrumentId,String symbol,String state,int evaluations,int strategies,
            String reason,String revision,Instant updatedAt){}
    public record Stage(String key,String state,String evidence){}
    public record ModelReceipt(String key,String status,Instant createdAt,String fingerprint,
            int instruments,long trainingTrades,long holdoutTrades,int regimeParameters,
            int fallbackParameters,BigDecimal holdoutBrier,BigDecimal baselineBrier,
            boolean holdoutPreviouslyObserved){}
    public record Snapshot(String cohort,LocalDate from,LocalDate through,int developmentSessions,
            int holdoutSessions,int total,int queued,int running,int completed,int incomplete,int failed,
            int evaluations,int targetEvaluations,List<Stock> stocks,List<Stage> stages,List<ModelReceipt> models){
        public Snapshot{stocks=List.copyOf(stocks);stages=List.copyOf(stages);models=List.copyOf(models);}
    }
    public static Snapshot read(JdbcTemplate jdbc,String owner,UUID run){
        var stocks=jdbc.query("""
            SELECT e.instrument_id,q.symbol,e.state,e.evaluation_count,e.strategy_count,e.reason,
                   e.evaluator_revision,e.updated_at
            FROM mind_history_extended_replay e
            JOIN mind_history_ingestion_replay q ON q.run_id=e.run_id AND q.instrument_id=e.instrument_id
            JOIN mind_history_ingestion_run r ON r.id=e.run_id
            WHERE r.owner_subject=? AND e.run_id=? AND e.cohort_key='PRE_CAS_200_V1'
            ORDER BY CASE e.state WHEN 'RUNNING' THEN 0 WHEN 'FAILED' THEN 1
                WHEN 'INCOMPLETE_DATA' THEN 2 WHEN 'COMPLETE_UNCERTIFIED' THEN 3 ELSE 4 END,
                e.updated_at DESC,q.symbol
            """,(rs,n)->new Stock(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getInt(4),
                rs.getInt(5),rs.getString(6),rs.getString(7),rs.getTimestamp(8).toInstant()),owner,run);
        int queued=count(stocks,"QUEUED"),running=count(stocks,"RUNNING"),
            completed=count(stocks,"COMPLETE_UNCERTIFIED"),incomplete=count(stocks,"INCOMPLETE_DATA"),
            failed=count(stocks,"FAILED");
        String state=stocks.isEmpty()?"NOT_STARTED":running>0?"RUNNING":queued>0?"QUEUED":
            incomplete+failed>0?"PARTIAL":"COMPLETE_UNCERTIFIED";
        var models=jdbc.query("""
            SELECT m.model_key,m.receipt_json->>'status',m.created_at,m.receipt_sha256,
              jsonb_array_length(m.receipt_json->'cohortInstruments'),
              (m.receipt_json->>'trainingTrades')::bigint,(m.receipt_json->>'holdoutTrades')::bigint,
              jsonb_array_length(m.receipt_json->'regimeParameters'),
              jsonb_array_length(m.receipt_json->'fallbackParameters'),
              (m.receipt_json->>'holdoutBrier')::numeric,(m.receipt_json->>'baselineBrier')::numeric,
              (m.receipt_json->>'holdoutPreviouslyObserved')::boolean
            FROM mind_statistical_learning_receipt m
            JOIN mind_history_ingestion_run r ON r.id=m.run_id
            WHERE r.owner_subject=? AND m.run_id=? ORDER BY m.model_key
            """,(rs,n)->new ModelReceipt(rs.getString(1),rs.getString(2),rs.getTimestamp(3).toInstant(),
              rs.getString(4),rs.getInt(5),rs.getLong(6),rs.getLong(7),rs.getInt(8),rs.getInt(9),
              rs.getBigDecimal(10),rs.getBigDecimal(11),rs.getBoolean(12)),owner,run);
        return new Snapshot("PRE_CAS_200_V1",LocalDate.of(2025,10,7),LocalDate.of(2026,7,31),100,100,
                stocks.size(),queued,running,completed,incomplete,failed,
                stocks.stream().filter(s->"COMPLETE_UNCERTIFIED".equals(s.state())).mapToInt(Stock::evaluations).sum(),
                stocks.size()*100,stocks,List.of(
                    new Stage("HISTORICAL_REPLAY",state,"Persisted instrument checkpoints"),
                    new Stage("REGIME_AND_CHRONOLOGY",completed>0?"EVIDENCE_AVAILABLE":"AWAITING_REPLAY",
                            "Available in completed instrument results"),
                    new Stage("MATHEMATICAL_MODELS",models.isEmpty()?"AWAITING_EVIDENCE":"EVIDENCE_AVAILABLE",
                            models.isEmpty()?"No validated statistical receipt yet":"Persisted development-fit statistical model"),
                    new Stage("ML_TRAINING","NO_RUNTIME_TELEMETRY","No persisted model-run receipt connected"),
                    new Stage("AI_INFERENCE","NO_RUNTIME_TELEMETRY","No persisted model-run receipt connected"),
                    new Stage("MODEL_REGISTRY",models.isEmpty()?"NO_RUNTIME_TELEMETRY":"EVIDENCE_AVAILABLE",
                            models.isEmpty()?"No persisted model-run receipt connected":"Private statistical receipt storage; ML registry not yet connected"),
                    new Stage("PROMOTION","NOT_AUTHORIZED","Research does not authorize trading")),models);
    }
    private static int count(List<Stock> rows,String state){
        return (int)rows.stream().filter(s->state.equals(s.state())).count();
    }
    /** Return a bounded single-instrument result, never raw market candles or owner identity. */
    public static java.util.Optional<String> result(JdbcTemplate jdbc,String owner,UUID run,long instrument){
        if(run==null||instrument<=0)return java.util.Optional.empty();
        return jdbc.query("""
            SELECT e.result_json::text FROM mind_history_extended_replay e
            JOIN mind_history_ingestion_run r ON r.id=e.run_id
            WHERE r.owner_subject=? AND e.run_id=? AND e.instrument_id=?
              AND e.cohort_key='PRE_CAS_200_V1' AND e.state='COMPLETE_UNCERTIFIED'
            """,(rs,n)->rs.getString(1),owner,run,instrument).stream().findFirst();
    }
}
