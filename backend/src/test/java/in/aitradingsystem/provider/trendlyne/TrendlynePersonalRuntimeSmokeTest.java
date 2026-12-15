package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Operator-invoked acceptance only; never runs in ordinary CI.
 * Requires authorized personal-use credentials and at least three reserved
 * provider tool calls. Does not log credentials, raw responses or prices.
 * No trading, persistence or automatic retries.
 */
@EnabledIfEnvironmentVariable(named="MINTTICK_TRENDLYNE_PERSONAL_SMOKE", matches="true")
class TrendlynePersonalRuntimeSmokeTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void resolvesStockAndParameterThenRetrievesActualStockData() throws Exception {
        String url = configuredEndpoint();

        var client = new TrendlyneMcpDiscovery();
        // Manual acceptance reservation only, not the production account quota ledger.
        var one = new TrendlyneRequestPlanner.Budget(1,1,0);
        var entities = payload(client.call(url,TrendlyneToolRequest.searchEntities("INFY"),one));
        var stocks = entities.path("data");
        assertTrue(stocks.isArray(), "Expected stock search result");
        boolean foundStock = false;
        for (JsonNode row : stocks)
            if ("INFY".equals(row.path("nse_code").asText())) foundStock = true;
        assertTrue(foundStock,"Expected exact NSE stock identifier");

        var metrics = payload(client.call(url,TrendlyneToolRequest.searchParameters("ROE Annual"),one));
        var candidates = metrics.isArray() ? metrics : metrics.path("data");
        assertTrue(candidates.isArray(),"Expected financial parameter results");
        boolean foundMetric = false;
        for (JsonNode row : candidates)
            if ("roea".equals(row.path("parameter").asText())) foundMetric = true;
        assertTrue(foundMetric,"Expected documented annual ROE parameter");

        var result = payload(client.call(url,TrendlyneToolRequest.stockValues(List.of("INFY"),List.of("roea")),one));
        // Validate a numeric observation, not its market accuracy or freshness.
        assertTrue(containsRequestedMetric(result),
            "Expected numeric annual ROE for requested stock; unknown formats fail acceptance");
    }

    /** Targeted pre-deployment gate. Run this method alone after explicitly
     * reserving one provider call in the operator's allocation. No live trading,
     * retries, raw response logging, or deployment. */
    @Test void verifiesActualStockValueAndMindNormalization() {
        String url = configuredEndpoint();
        JsonNode envelope;
        try {
            envelope = new TrendlyneMcpDiscovery().call(url,
                TrendlyneToolRequest.stockValues(List.of("INFY"),List.of("roea")),
                new TrendlyneRequestPlanner.Budget(1,1,0));
        } catch (TrendlyneMcpDiscovery.DiscoveryException ex) {
            fail("MCP_EXCHANGE_FAILED: " + ex.reason().name());
            return;
        } catch (RuntimeException ex) {
            fail("MCP_EXCHANGE_FAILED: unexpected runtime failure");
            return;
        }
        String shape = responseShape(envelope);
        JsonNode parsed;
        try {
            parsed = payload(envelope);
        } catch (RuntimeException ex) {
            fail("PAYLOAD_DECODE_FAILED: " + shape);
            return;
        }
        var batch = new TrendlyneRequestPlanner.Batch(List.of("INFY"),List.of("roea"));
        var observations = TrendlyneNumericBatch.normalize(parsed,batch);
        String detail = shape + "; payload=" + parsed.getNodeType().name()
            + "; data=" + parsed.path("data").getNodeType().name();
        assertTrue(containsRequestedMetric(parsed),"REQUESTED_METRIC_UNVERIFIED: " + detail);
        assertEquals(1,observations.size(),"MIND_NORMALIZATION_FAILED: " + detail);
        assertEquals("INFY",observations.get(0).stockCode());
        assertEquals("roea",observations.get(0).parameter());
        assertNotNull(observations.get(0).value());
        System.out.println("TRENDLYNE_REAL_PROVIDER_ACCEPTANCE: VERIFIED; numeric_observations=1");
    }

    private static String responseShape(JsonNode envelope) {
        // Fixed field names and node types only; never log response values or URLs.
        return "structuredContent=" + envelope.path("structuredContent").getNodeType().name()
            + "; content=" + envelope.path("content").getNodeType().name()
            + "; content_items=" + (envelope.path("content").isArray()
                ? envelope.path("content").size() : 0)
            + "; isError=" + envelope.path("isError").asBoolean(false);
    }

    private static String configuredEndpoint() {
        try (SsmClient ssm = SsmClient.builder().region(Region.AP_SOUTH_1)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(12))).build()) {
            var p = ssm.getParameter(GetParameterRequest.builder()
                .name(TrendlynePersonalResearchService.PARAMETER).withDecryption(true).build()).parameter();
            if (p == null || p.type() != ParameterType.SECURE_STRING
                || !TrendlynePersonalResearchService.PARAMETER.equals(p.name()))
                fail("Secure provider credential unavailable");
            if (p.value() == null || p.value().isBlank()) fail("Secure provider credential unavailable");
            return p.value();
        } catch (RuntimeException e) { throw new AssertionError("Secure provider credential unavailable"); }

    }

    static boolean containsRequestedMetric(JsonNode result) {
        return TrendlyneAcceptanceEvidence.containsRequestedMetric(result);
    }
    static boolean numericTable(String table) {
        return TrendlyneAcceptanceEvidence.numericTable(table);
    }
    static JsonNode payload(JsonNode envelope) {
        return TrendlyneAcceptanceEvidence.payload(envelope);
    }
}
