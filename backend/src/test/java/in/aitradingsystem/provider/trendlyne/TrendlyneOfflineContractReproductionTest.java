package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Offline contract reproduction: synthetic fixtures only. No credentials, HTTP calls,
 * provider quota, databases, deployment, or real trade execution. */
class TrendlyneOfflineContractReproductionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TrendlyneRequestPlanner.Batch BATCH =
        new TrendlyneRequestPlanner.Batch(List.of("INFY"),List.of("roea"));
    private static final String MARKDOWN = "| NSE Code | ROE Annual % |\n|---|---|\n| INFY | 25.4% |";
    private static final TrendlyneToolRequest REQUEST =
        TrendlyneToolRequest.stockValues(List.of("INFY"),List.of("roea"));

    @Test void structuredControlWorksInBothAcceptanceAndResearch() throws Exception {
        var envelope = JSON.readTree("{\"structuredContent\":{\"data\":[{\"nse_code\":\"INFY\",\"roea\":25.4}]}}");
        var payload = TrendlyneAcceptanceEvidence.payload(envelope);
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload));
        assertEquals(1,TrendlyneNumericBatch.normalize(payload,BATCH).size());
    }

    @Test void markdownAcceptedByConnectivityMustAlsoReachMindResearch() {
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",MARKDOWN);
        var payload = TrendlyneAcceptanceEvidence.payload(envelope);
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload));
        assertEquals(1,TrendlyneNumericBatch.normalize(payload,BATCH).size(),
            "Markdown accepted by connectivity must produce a numeric research observation");
    }

    @Test void exactSimpleArraySchemaIsAccepted() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","required":["stock_codes","parameters"],"properties":{
              "stock_codes":{"type":"array","items":{"type":"string"}},
              "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertDoesNotThrow(() -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema));
    }

    @Test void equivalentNullableArraySchemaShouldAcceptValidArrayArguments() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","required":["stock_codes","parameters"],"properties":{
              "stock_codes":{"anyOf":[{"type":"array","items":{"type":"string"}},{"type":"null"}]},
              "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertDoesNotThrow(() -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema),
            "A valid array must be recognized when explicitly permitted by anyOf");
    }

    @Test void incompatibleSchemaMustStillBeRejected() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","properties":{"stock_codes":{"type":"string"},
                "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
            () -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema));
    }

    @Test void markdownEndToEndResearchMustYieldObservationAndReuse() {
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(new TrendlynePersonalQuotaGateway.Status(
            true,"PRO",60,1200,2,2,58,"CONNECTIVITY_VERIFIED",true,"MINTTICK_LOCAL_ROLLING"));
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",MARKDOWN);
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,envelope));
        var now = Instant.parse("2026-12-15T10:00:00Z");
        var snapshot = new MindEnrichmentPriority.Snapshot(now,now,1,1,0,1,0,
            List.of(new MindEnrichmentPriority.Candidate(1L,"INFY",4)));
        var service = new TrendlyneMindResearchService(gateway);
        var result = service.research(snapshot,Map.of(1L,"INFY"),List.of("roea"));
        assertEquals("NORMALIZED",result.state(),"A valid Markdown response must not be discarded");
        assertEquals(1,result.observations().size());
        assertEquals("REUSED",service.research(snapshot,Map.of(1L,"INFY"),List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void providerErrorMustNeverBecomeFinancialData() throws Exception {
        var envelope = JSON.readTree("""
            {"isError":true,"structuredContent":{"data":[{"nse_code":"INFY","roea":25.4}]}}
            """);
        assertThrows(IllegalStateException.class,() -> TrendlyneAcceptanceEvidence.payload(envelope));
    }
}
