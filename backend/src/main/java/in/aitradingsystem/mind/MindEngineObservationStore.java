package in.aitradingsystem.mind;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Durable derived research observations. No execution dependencies. */
@Repository
public class MindEngineObservationStore {
    private final JdbcTemplate jdbc;
    public MindEngineObservationStore(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public record Observation(String engine,Instant cycleAt,Instant evaluatedAt,String symbol,String strategy,
        String status,String signal,String reason,String source,Instant barAt,String revision,String optionPlanJson){
        public Observation(String engine,Instant cycleAt,Instant evaluatedAt,String symbol,String strategy,
            String status,String signal,String reason,String source,Instant barAt,String revision){
            this(engine,cycleAt,evaluatedAt,symbol,strategy,status,signal,reason,source,barAt,revision,null);
        }
    }
    @org.springframework.transaction.annotation.Transactional
    public void append(List<Observation> observations){
        if(observations.size()>2500)throw new IllegalArgumentException("Observation batch exceeds bound");
        if(observations.isEmpty())return;
        jdbc.batchUpdate("""
            INSERT INTO mind_engine_observation(engine,cycle_at,evaluated_at,symbol,strategy,status,signal,reason,source,bar_at,revision,option_plan)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT(engine,cycle_at,symbol,strategy) DO NOTHING
            """,observations,250,(ps,r)->{
                ps.setString(1,r.engine());ps.setTimestamp(2,Timestamp.from(r.cycleAt()));
                ps.setTimestamp(3,Timestamp.from(r.evaluatedAt()));ps.setString(4,r.symbol());ps.setString(5,r.strategy());
                ps.setString(6,r.status());ps.setString(7,r.signal());ps.setString(8,r.reason());
                ps.setString(9,r.source());ps.setTimestamp(10,r.barAt()==null?null:Timestamp.from(r.barAt()));ps.setString(11,r.revision());ps.setString(12,r.optionPlanJson());
            });
    }
    public boolean hasCycle(String engine,Instant cycle){
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mind_engine_observation WHERE engine=? AND cycle_at=?)",
            Boolean.class,engine,Timestamp.from(cycle)));
    }
}
