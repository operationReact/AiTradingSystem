package in.aitradingsystem.mind;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@Transactional
class MindEngineObservationIT extends AbstractPostgresIT {
    @Autowired MindEngineObservationStore store;
    @Autowired JdbcTemplate jdbc;
    @Test void recordsIndependentDecisionsIdempotentlyAndExposesThemInUnifiedView(){
        Instant at=Instant.parse("2026-12-18T05:00:00Z");
        String symbol="TEST-"+UUID.randomUUID();
        var candidate=new MindEngineObservationStore.Observation("OPTIONS_POSITIONAL",at,at,symbol,
            "strategy.STR-196","RESEARCH_CANDIDATE","STRUCTURE_SETUP","REGIME_RANGE | QUALIFIED","UPSTOX_RESEARCH",at.minusSeconds(86400),"test-v1");
        var blocked=new MindEngineObservationStore.Observation("FUTURES_INTRADAY",at,at,symbol,
            "strategy.STR-175","BLOCKED","NONE","ACCOUNT_CONTEXT_REQUIRED",null,null,"test-v1");
        store.append(List.of(candidate,blocked));store.append(List.of(candidate,blocked));
        assertEquals(2L,jdbc.queryForObject("SELECT count(*) FROM mind_analysis_observations WHERE symbol=?",Long.class,symbol));
        assertEquals("BLOCKED",jdbc.queryForObject("SELECT status FROM mind_analysis_observations WHERE symbol=? AND engine='FUTURES_INTRADAY'",String.class,symbol));
    }
}
