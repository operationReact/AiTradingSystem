package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.BrokerCapabilityRegistry;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.ScanContext;
import in.aitradingsystem.scanner.MindLiveResearchEvaluator;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindLiveResearchSignalStoreIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;
    @Test void rightsGateAndReplayPreserveOneResearchOnlySignal(){
        Instant open=Instant.parse("2026-12-14T03:45:00Z"),now=open.plusSeconds(305);
        UUID catalogue=UUID.randomUUID();
        long id=1+(catalogue.getLeastSignificantBits()&Long.MAX_VALUE)%1_000_000_000L;
        String source="UPSTOX_FINALIZED_MINUTE_AGGREGATE";
        var p=BigDecimal.valueOf(100);
        var candle=new MarketCandle(0,id,"NSE","TEST-EQ","100",catalogue,"FIVE_MINUTE",open,p,p,p,p,100L,source,now);
        var ctx=new ScanContext(id,"TEST-EQ","NSE","FIVE_MINUTE",now,List.of(candle));
        var direction=IntradayDirectionalResearchScanner.Direction.LONG;
        var rule=new MindLiveResearchEvaluator.Rule("STR-002",direction);
        var signal=new IntradayDirectionalResearchScanner.Signal("STR-002",direction,id,"TEST-EQ","NSE","FIVE_MINUTE",
            open,now,p,BigDecimal.valueOf(99),BigDecimal.valueOf(102),List.of("TEST"));
        var batch=new MindLiveResearchEvaluator.Batch(id,open,List.of(
            new MindLiveResearchEvaluator.Result(rule,MindLiveResearchEvaluator.Outcome.OBSERVATION,signal)));
        var rights=mock(GoldenSourceRightsRepository.class);
        var store=new MindLiveResearchSignalStore(jdbc,rights,Clock.fixed(now,ZoneOffset.UTC),"a".repeat(40));
        try{
            assertEquals(1,store.record(BrokerCapabilityRegistry.Broker.UPSTOX,source,ctx,batch).withheld());
            assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM mind_live_research_signal WHERE catalogue_version=?",Long.class,catalogue));
            when(rights.isPermitted(eq("UPSTOX"),eq("live_equity"),any(),eq(now))).thenReturn(true);
            assertEquals(1,store.record(BrokerCapabilityRegistry.Broker.UPSTOX,source,ctx,batch).inserted());
            assertEquals(1,store.record(BrokerCapabilityRegistry.Broker.UPSTOX,source,ctx,batch).duplicate());
            assertEquals("RESEARCH_ONLY",jdbc.queryForObject("SELECT decision_posture FROM mind_live_research_signal WHERE catalogue_version=?",String.class,catalogue));
            assertEquals(1L,jdbc.queryForObject("SELECT count(*) FROM mind_live_research_signal WHERE catalogue_version=?",Long.class,catalogue));
        }finally{jdbc.update("DELETE FROM mind_live_research_signal WHERE catalogue_version=?",catalogue);}
    }
}
