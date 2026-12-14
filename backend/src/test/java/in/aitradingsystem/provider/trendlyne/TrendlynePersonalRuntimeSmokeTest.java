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
        String url;
        try (SsmClient ssm = SsmClient.builder().region(Region.AP_SOUTH_1)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(12))).build()) {
            var p = ssm.getParameter(GetParameterRequest.builder()
                .name(TrendlynePersonalResearchService.PARAMETER).withDecryption(true).build()).parameter();
            if (p == null || p.type() != ParameterType.SECURE_STRING
                || !TrendlynePersonalResearchService.PARAMETER.equals(p.name()))
                fail("Secure provider credential unavailable");
            url = p.value();
        } catch (RuntimeException e) { fail("Secure provider credential unavailable"); return; }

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
        // Provider documents a markdown table OR structured values. This checks
        // presence of the stock and metric only, not price or numerical accuracy.
        String representation = result.toString();
        assertTrue(representation.toUpperCase(java.util.Locale.ROOT).contains("INFY")
            || representation.toLowerCase(java.util.Locale.ROOT).contains("infosys"),
            "Expected requested stock in provider result");
        assertTrue(representation.toLowerCase(java.util.Locale.ROOT).contains("roe"),
            "Expected requested metric in provider result");
    }

    static JsonNode payload(JsonNode envelope) {
        try {
            if (envelope.path("structuredContent").isObject())
                return envelope.path("structuredContent");
            for (JsonNode item : envelope.path("content")) {
                if ("text".equals(item.path("type").asText()) && item.path("text").isTextual()) {
                    JsonNode value = JSON.readTree(item.path("text").asText());
                    if (value != null && !"error".equalsIgnoreCase(value.path("status").asText())
                        && !value.path("error").isTextual()) return value;
                }
            }
        } catch (Exception ignored) { /* never disclose provider response */ }
        throw new IllegalStateException("Unexpected provider result format");
    }
}
