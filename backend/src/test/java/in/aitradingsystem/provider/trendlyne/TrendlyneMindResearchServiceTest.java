package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendlyneMindResearchServiceTest {
    private final TrendlynePersonalQuotaGateway gateway = mock(TrendlynePersonalQuotaGateway.class);
    private final TrendlyneMindResearchService service = new TrendlyneMindResearchService(gateway);
    private static final Instant NOW=Instant.parse("2026-12-14T10:00:00Z");
    private static final MindEnrichmentPriority.Snapshot SNAPSHOT =
        new MindEnrichmentPriority.Snapshot(NOW,NOW,2,2,0,2,0,List.of(
            new MindEnrichmentPriority.Candidate(1L,"INFY",4),
            new MindEnrichmentPriority.Candidate(2L,"TCS",2)));
    private static final Map<Long,String> CODES=Map.of(1L,"INFY",2L,"TCS");

    private void status(boolean enabled, int remaining, boolean verified, String state) {
        when(gateway.status()).thenReturn(new TrendlynePersonalQuotaGateway.Status(
            enabled,"PRO",10,100,0,0,remaining,state,verified,"MINTTICK_LOCAL_ROLLING"));
    }

    @Test void refusesUnverifiedConnectivityAndDisabledGateway() {
        status(false,0,false,"DISABLED");
        assertEquals("DISABLED",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        status(true,10,false,"CONNECTIVITY_UNVERIFIED");
        assertEquals("CONNECTIVITY_UNVERIFIED",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,never()).execute(any());
    }

    @Test void authorizedWorkerBatchEstablishesConnectivityWithoutExtraProbe() throws Exception {
        status(true,10,false,"CONNECTIVITY_UNVERIFIED");
        var envelope=new ObjectMapper().readTree("""
            {"structuredContent":{"data":[{"stock_code":"INFY","roea":12.5}]}}
            """);
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,envelope));
        assertEquals("CONNECTIVITY_UNVERIFIED",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        var result=service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea"));
        assertEquals("NORMALIZED",result.state());
        assertEquals(1,result.observations().size());
        verify(gateway,times(1)).execute(any());
        verify(gateway,times(1)).recordNormalizedBatchAcceptance();
        verify(gateway,never()).verifyConnectivity();
        status(true,9,true,"CONNECTIVITY_VERIFIED");
        assertEquals("REUSED",service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void automaticFailureDoesNotVerifyConnectivityOrBypassCooldown() {
        status(true,10,false,"CONNECTIVITY_UNVERIFIED");
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.PROVIDER_FAILED,null));
        assertEquals("PROVIDER_FAILED",service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea")).state());
        assertEquals("RECENT_ATTEMPT",service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
        verify(gateway,never()).recordNormalizedBatchAcceptance();
    }

    @Test void automaticPathStillRequiresEnabledGatewayAndLocalQuota() {
        status(false,0,false,"DISABLED");
        assertEquals("DISABLED",service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea")).state());
        status(true,0,false,"QUOTA_EXHAUSTED");
        assertEquals("QUOTA_EXHAUSTED",service.researchVerifiedCandidates(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,never()).execute(any());
    }

    @Test void normalizesOnlyPlannedMetricsAndReusesIdenticalRequest() throws Exception {
        status(true,10,true,"CONNECTIVITY_VERIFIED");
        var envelope=new ObjectMapper().readTree("""
            {"structuredContent":{"data":[{"stock_code":"INFY","roea":12.5,"other":9},
             {"stock_code":"TCS","roea":20},{"stock_code":"OTHER","roea":99}]}}
            """);
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,envelope));
        var result=service.research(SNAPSHOT,CODES,List.of("roea"));
        assertEquals("NORMALIZED",result.state());
        assertEquals(2,result.observations().size());
        assertEquals("INFY",result.observations().get(0).stockCode());
        assertEquals("roea",result.observations().get(0).parameter());
        assertNotNull(result.acquiredAt());
        var repeat=service.research(SNAPSHOT,CODES,List.of("roea"));
        assertEquals("REUSED",repeat.state());
        assertEquals(result.acquiredAt(),repeat.acquiredAt());
        assertEquals(result.observations(),repeat.observations());
        assertEquals("RECENT_ATTEMPT",service.research(SNAPSHOT,CODES,List.of("pe")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void reusesOnlyFullyCoveredSubsetsAndKeepsOriginalAcquisitionTime() throws Exception {
        status(true,10,true,"CONNECTIVITY_VERIFIED");
        var envelope=new ObjectMapper().readTree("""
            {"structuredContent":{"data":[{"stock_code":"INFY","roea":12.5,"pettm":18},
             {"stock_code":"TCS","roea":20}]}}
            """);
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,envelope));
        var batch=service.research(SNAPSHOT,CODES,List.of("roea","pettm"));
        assertEquals("NORMALIZED",batch.state());
        assertEquals(3,batch.observations().size());
        assertEquals(4,batch.requestedObservations());
        assertEquals(1,batch.missingObservations());
        assertEquals(0,batch.deferredCalls());
        var subset=service.research(SNAPSHOT,Map.of(1L,"INFY"),List.of("pettm"));
        assertEquals("REUSED",subset.state());
        assertEquals(batch.acquiredAt(),subset.acquiredAt());
        assertEquals(1,subset.observations().size());
        assertEquals(1,subset.requestedObservations());
        assertEquals(0,subset.missingObservations());
        assertEquals("INFY",subset.observations().get(0).stockCode());
        assertEquals("pettm",subset.observations().get(0).parameter());
        var missing=service.research(SNAPSHOT,Map.of(2L,"TCS"),List.of("pettm"));
        assertEquals("RECENT_ATTEMPT",missing.state());
        assertEquals(1,missing.requestedObservations());
        assertEquals(1,missing.missingObservations());
        assertEquals(1,missing.deferredCalls());
        var reordered=service.research(SNAPSHOT,CODES,List.of("roea"));
        assertEquals("REUSED",reordered.state());
        assertEquals(2,reordered.observations().size());
        status(true,10,false,"CONNECTIVITY_UNVERIFIED");
        assertEquals("RECENT_ATTEMPT",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void neverRetriesAmbiguousFailureDuringReuseWindow() {
        status(true,10,true,"CONNECTIVITY_VERIFIED");
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.PROVIDER_FAILED,null));
        assertEquals("PROVIDER_FAILED",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        assertEquals("RECENT_ATTEMPT",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void refusesUnmappedCandidatesAndExhaustedQuota() {
        status(true,0,true,"QUOTA_EXHAUSTED");
        assertEquals("NO_MAPPED_BATCH",service.research(SNAPSHOT,Map.of(),List.of("roea")).state());
        assertEquals("QUOTA_EXHAUSTED",service.research(SNAPSHOT,CODES,List.of("roea")).state());
        verify(gateway,never()).execute(any());
    }
}
