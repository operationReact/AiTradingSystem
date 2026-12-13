package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository.Use;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindLiveDecisionEvidenceServiceTest {
    private static final Instant NOW=Instant.parse("2026-12-14T04:00:00Z");
    private final GoldenSourceRightsRepository rights=mock(GoldenSourceRightsRepository.class);
    private final MindExecutionRoutePlanner planner=mock(MindExecutionRoutePlanner.class);
    private final MindLiveDecisionEvidenceService service=new MindLiveDecisionEvidenceService(
        mock(JdbcTemplate.class),rights,planner,Clock.fixed(NOW,ZoneOffset.UTC));

    private MindLiveDecisionEvidenceService.Observation observation(Instant evaluated,Instant expiry){
        return new MindLiveDecisionEvidenceService.Observation(UUID.randomUUID(),1,"TEST","STR-002",
                "LONG","UPSTOX",evaluated.minusSeconds(300),evaluated,expiry,"a".repeat(40));
    }

    @Test void freshnessDoesNotGrantDispatch(){
        var fresh=MindLiveDecisionEvidenceService.decision(observation(NOW.minusSeconds(1),NOW.plusSeconds(1)),NOW);
        var expired=MindLiveDecisionEvidenceService.decision(observation(NOW.minusSeconds(1),NOW),NOW);
        var future=MindLiveDecisionEvidenceService.decision(observation(NOW.plusSeconds(1),NOW.plusSeconds(300)),NOW);
        assertEquals("UNEXPIRED",fresh.freshness());
        assertEquals("EXPIRED",expired.freshness());
        assertEquals("FUTURE",future.freshness());
        for(var d:List.of(fresh,expired,future)){
            assertEquals("RESEARCH_ONLY",d.posture());
            assertFalse(d.orderDispatchAuthorized());
        }
    }

    @Test void sourceDisplayRequiresAllThreeRights(){
        when(rights.isPermitted("UPSTOX","live_equity",Use.MODEL_INFERENCE,NOW)).thenReturn(true);
        when(rights.isPermitted("UPSTOX","live_equity",Use.RAW_RETENTION,NOW)).thenReturn(true);
        assertFalse(service.displayAllowed("UPSTOX",NOW));
        when(rights.isPermitted("UPSTOX","live_equity",Use.END_USER_DISPLAY,NOW)).thenReturn(true);
        assertTrue(service.displayAllowed("UPSTOX",NOW));
        when(rights.isPermitted("UPSTOX","live_equity",Use.RAW_RETENTION,NOW)).thenReturn(false);
        assertFalse(service.displayAllowed("UPSTOX",NOW));
    }

    @Test void qualificationRedactsProviderAndStrategyWithoutDisplayRights(){
        UUID owner=UUID.randomUUID(),room=UUID.randomUUID(),signal=UUID.randomUUID();
        when(planner.plan(owner,room,signal)).thenReturn(new MindExecutionRoutePlanner.Plan(
            room,signal,"FLATTRADE","PAPER_SIMULATOR","UPSTOX","STR-002",true,
            List.of("SIGNAL_TO_ORDER_CONTRACT_NOT_CERTIFIED"),false,NOW));
        var result=service.qualify(owner,room,signal);
        assertNull(result.dataProvider());
        assertNull(result.strategyId());
        assertFalse(result.orderDispatchAuthorized());
        assertEquals(List.of("SIGNAL_DISPLAY_RIGHTS_UNAVAILABLE"),result.blockers());
    }

    @Test void queryLimitIsBounded(){
        assertThrows(IllegalArgumentException.class,()->service.recent(0));
        assertThrows(IllegalArgumentException.class,()->service.recent(101));
    }
}
