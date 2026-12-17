package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.scanner.MindLiveRuntime;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Transactional
class MindEquityForwardPaperIT extends AbstractPostgresIT {
    private static final Instant NOW=Instant.parse("2026-11-12T04:00:10Z");
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerIdentityStore identities;
    @Autowired MarketSessionCalendar calendar;

    @Test void actualPostgresVirtualLongAndShortLifecycleWithoutCertificationOrWallet(){
        String subject=UUID.randomUUID().toString();
        UUID owner=identities.provisionVerifiedIdentity("cognito","https://example.test/forward-it",subject,
            "Forward IT","forward-"+subject+"@example.test").id();
        UUID catalogue=UUID.randomUUID();
        long instrument=12345678L;
        jdbc.update("UPDATE trading_execution_mode SET active_mode='PAPER',order_execution_mode='MANUAL' WHERE id=1");
        jdbc.update("UPDATE trading_control SET new_orders_halted=FALSE,reason=NULL WHERE id=1");
        signal(instrument,catalogue,"STR-001","LONG",95,110);
        signal(instrument,catalogue,"STR-002","SHORT",105,90);
        var runtime=mock(MindLiveRuntime.class);
        var rights=mock(GoldenSourceRightsRepository.class);
        when(rights.isPermitted(eq("UPSTOX"),eq("live_equity"),any(),any())).thenReturn(true);
        when(runtime.forwardQuotes()).thenReturn(quotes(instrument,catalogue,NOW.minusSeconds(12),"100"));
        var service=new MindEquityForwardPaperService(jdbc,runtime,rights,calendar,Clock.fixed(NOW,ZoneOffset.UTC));
        assertEquals(0,service.poll(subject).entries()); // tick predates receipt
        when(runtime.forwardQuotes()).thenReturn(quotes(instrument,catalogue,NOW.minusSeconds(2),"100"));
        assertEquals(2,service.poll(subject).entries());
        assertEquals(0,service.poll(subject).entries());
        assertEquals(0,service.poll("not-the-owner").entries());
        Instant later=NOW.plusSeconds(20);
        when(runtime.forwardQuotes()).thenReturn(quotes(instrument,catalogue,later.minusSeconds(1),"111"));
        var next=new MindEquityForwardPaperService(jdbc,runtime,rights,calendar,Clock.fixed(later,ZoneOffset.UTC));
        jdbc.update("UPDATE trading_control SET new_orders_halted=TRUE,reason='TEST_ONLY' WHERE id=1");
        var closed=next.poll(subject);
        assertEquals(2,closed.exits());
        assertEquals(0,closed.entries());
        assertFalse(closed.liveMoney());
        assertEquals(1L,jdbc.queryForObject("""
            SELECT count(*) FROM mind_equity_forward_paper WHERE owner_id=? AND direction='LONG'
                AND exit_reason='TARGET' AND net_pnl>0
            """,Long.class,owner));
        assertEquals(1L,jdbc.queryForObject("""
            SELECT count(*) FROM mind_equity_forward_paper WHERE owner_id=? AND direction='SHORT'
                AND exit_reason='STOP' AND net_pnl<0
            """,Long.class,owner));
        assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM customer_paper_manual_order WHERE user_id=?",Long.class,owner));
        assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM customer_upstox_fno_live_order WHERE user_id=?",Long.class,owner));
    }
    private void signal(long instrument,UUID catalogue,String strategy,String direction,int stop,int target){
        Instant bar=NOW.minusSeconds(310);
        jdbc.update("""
            INSERT INTO mind_live_research_signal(signal_id,instrument_id,catalogue_version,exchange,trading_symbol,
                strategy_id,direction,candle_interval,candle_at,evaluated_at,expires_at,reference_price,
                invalidation_price,target_price,data_provider,source_tag,source_digest,evaluator_revision,recorded_at)
            VALUES (?,?,?,'NSE','FORWARDIT-EQ',?,?,'FIVE_MINUTE',?,?,?,100,?,?,
                'UPSTOX','TEST_FIXTURE',?,?,?)
            """,UUID.randomUUID(),instrument,catalogue,strategy,direction,Timestamp.from(bar),
            Timestamp.from(bar.plusSeconds(300)),Timestamp.from(bar.plusSeconds(600)),stop,target,
            "b".repeat(64),"a".repeat(40),Timestamp.from(NOW.minusSeconds(5)));
    }
    private static MindLiveRuntime.ForwardQuotes quotes(long id,UUID catalogue,Instant tick,String price){
        return new MindLiveRuntime.ForwardQuotes("UPSTOX",NOW.minusSeconds(600),
            Map.of(id,new MindEquityDataSource.Tick(id,"test",tick,tick,tick,new BigDecimal(price),100L)),
            Map.of(id,catalogue));
    }
    @Test void schedulerReportsWaitingForSessionWithoutStartingOrPollingSimulation(){
        var runtime=mock(MindLiveRuntime.class);
        var simulation=mock(MindEquityForwardPaperService.class);
        when(runtime.forwardQuotes()).thenReturn(new MindLiveRuntime.ForwardQuotes(null,null,Map.of(),Map.of()));
        when(simulation.owner("owner")).thenReturn(java.util.Optional.of(UUID.randomUUID()));
        when(simulation.paperMode()).thenReturn(true);
        var beforeOpen=Instant.parse("2026-11-12T02:00:00Z");
        var readiness=new in.aitradingsystem.marketdata.MindMarketDataGateway.Readiness(beforeOpen,java.util.List.of(),null);
        when(runtime.sourcePreflight()).thenReturn(new MindLiveRuntime.SourcePreflight(true,false,false,readiness));
        new MindEquityForwardPaperScheduler(runtime,simulation,
            Clock.fixed(beforeOpen,ZoneOffset.UTC),calendar,"owner",1500).poll();
        verify(runtime).recordAutomaticResearchState(MindLiveRuntime.AutomaticResearchState.WAITING_FOR_SESSION);
        verify(runtime,never()).startAvailable(anySet(),anyInt());
        verify(simulation,never()).poll(anyString());
    }
    @Test void schedulerReportsOwnerOrModeBlockWithoutStarting(){
        var runtime=mock(MindLiveRuntime.class);
        var simulation=mock(MindEquityForwardPaperService.class);
        when(runtime.forwardQuotes()).thenReturn(new MindLiveRuntime.ForwardQuotes(null,null,Map.of(),Map.of()));
        when(simulation.owner("owner")).thenReturn(java.util.Optional.empty());
        new MindEquityForwardPaperScheduler(runtime,simulation,
            Clock.fixed(NOW,ZoneOffset.UTC),calendar,"owner",1500).poll();
        verify(runtime).recordAutomaticResearchState(MindLiveRuntime.AutomaticResearchState.OWNER_OR_MODE_BLOCKED);
        verify(runtime,never()).sourcePreflight();
        verify(simulation,never()).poll(anyString());
    }
    @Test void allCurrentlyImplementedDirectionalRulesAreIncluded(){
        var rules=MindEquityForwardPaperScheduler.rules();
        assertEquals(75,rules.stream().map(r->r.strategyId()).distinct().count());
        assertEquals(100,rules.size());
    }
}
