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
        // Validate a numeric observation, not its market accuracy or freshness.
        assertTrue(containsRequestedMetric(result),
            "Expected numeric annual ROE for requested stock; unknown formats fail acceptance");
    }

    static boolean containsRequestedMetric(JsonNode result) {
        // A markdown table is accepted only when the metric column and stock row
        // are identifiable and their intersection is numeric. Unknown structured
        // layouts deliberately fail until observed and independently validated.
        if (result.isTextual()) return numericTable(result.asText());
        if (result.isArray()) {
            for (JsonNode row : result)
                if (containsRequestedMetric(row)) return true;
        }
        if (result.isObject()) {
            String stock = result.path("nse_code").asText(result.path("stock_code").asText(""));
            if ("INFY".equalsIgnoreCase(stock) && result.path("roea").isNumber()) return true;
            for (String field : List.of("data","table","markdown","result")) {
                if (result.has(field) && containsRequestedMetric(result.path(field))) return true;
            }
        }
        return false;
    }

    static boolean numericTable(String table) {
        int stockColumn=-1, roeColumn=-1;
        for (String line : table.split("\\R")) {
            if (!line.strip().startsWith("|")) continue;
            String[] cells = line.strip().substring(1).split("\\|",-1);
            if (stockColumn<0 || roeColumn<0) {
                int stock=-1, roe=-1;
                for (int i=0;i<cells.length;i++) {
                    String key=cells[i].strip().toLowerCase(java.util.Locale.ROOT).replace("*","");
                    if (List.of("stock","stock code","nse code","nse_code","stock_code","symbol","company","stock name").contains(key)) stock=i;
                    if (List.of("roea","roe annual %","roe annual").contains(key)) roe=i;
                }
                if (stock>=0 && roe>=0) { stockColumn=stock; roeColumn=roe; }
            } else if (cells.length>Math.max(stockColumn,roeColumn)) {
                String stock=cells[stockColumn].strip().replace("*","");
                String value=cells[roeColumn].strip().replace("%","").strip();
                if (List.of("INFY","Infosys","Infosys Ltd","Infosys Ltd.").stream().anyMatch(v->v.equalsIgnoreCase(stock))
                    && value.matches("[+-]?\\d+(?:\\.\\d+)?")) return true;
            }
        }
        return false;
    }

    static JsonNode payload(JsonNode envelope) {
        if (envelope == null || envelope.path("isError").asBoolean(false))
            throw new IllegalStateException("Provider reported an error");
        try {
            if (envelope.path("structuredContent").isObject())
                return checkedPayload(envelope.path("structuredContent"));
            for (JsonNode item : envelope.path("content")) {
                if (!"text".equals(item.path("type").asText()) || !item.path("text").isTextual()) continue;
                String text = item.path("text").asText();
                JsonNode value;
                try { value = JSON.readTree(text); }
                catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    if (numericTable(text)) return JSON.getNodeFactory().textNode(text);
                    continue;
                }
                if (value != null) return checkedPayload(value);
            }
        } catch (Exception ignored) { /* never disclose provider response */ }
        throw new IllegalStateException("Unexpected provider result format");
    }

    private static JsonNode checkedPayload(JsonNode value) {
        if (value == null || value.isNull() || value.path("isError").asBoolean(false)
            || "error".equalsIgnoreCase(value.path("status").asText())
            || "failed".equalsIgnoreCase(value.path("status").asText())
            || value.hasNonNull("error")) throw new IllegalStateException("Provider reported an error");
        return value;
    }
}
