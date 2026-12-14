package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneToolRequestTest {
    @Test void stockValuesUseDocumentedWireArgumentsAndDeduplicate() {
        var req = TrendlyneToolRequest.stockValues(List.of("INFY","INFY","RELIANCE"), List.of("roea","pettm"));
        assertEquals("get_stock_parameter_values",req.name());
        assertEquals(2,req.arguments().path("stock_codes").size());
        assertEquals("roea",req.arguments().path("parameters").get(0).asText());
        req.arguments().removeAll();
        assertTrue(req.arguments().has("stock_codes"));
    }
    @Test void enforcesBothBatchDimensions() {
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(
            IntStream.range(0,11).mapToObj(i->"S"+i).toList(),List.of("p")));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(
            List.of("INFY"),IntStream.range(0,51).mapToObj(i->"p"+i).toList()));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(List.of(),List.of("p")));
    }
    @Test void discoveryToolsHaveDocumentedNames() {
        assertEquals("search_entities",TrendlyneToolRequest.searchEntities("Infosys").name());
        assertEquals("search_financial_parameters",TrendlyneToolRequest.searchParameters("ROE").name());
    }
    @Test void constructsSingleReadOnlyRpc() {
        var rpc = new TrendlyneMcpDiscovery().toolCall(TrendlyneToolRequest.searchParameters("ROE"),12);
        assertEquals("tools/call",rpc.path("method").asText());
        assertEquals(12,rpc.path("id").asInt());
        assertEquals("ROE",rpc.path("params").path("arguments").path("query").asText());
    }
    @Test void exhaustedBudgetFailsBeforeNetworkAccess() {
        var ex = assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            new TrendlyneMcpDiscovery().call("invalid", TrendlyneToolRequest.searchParameters("ROE"),
                new TrendlyneRequestPlanner.Budget(0,0,0)));
        assertEquals(TrendlyneMcpDiscovery.Failure.BUDGET_EXHAUSTED,ex.reason());
    }
    @Test void providerErrorAndMalformedResultFailClosed() throws Exception {
        var client = new TrendlyneMcpDiscovery();
        var mapper = new ObjectMapper();
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            client.checkedToolResult(mapper.readTree("{\"isError\":true,\"content\":[]}")));
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            client.checkedToolResult(mapper.readTree("{}")));
        assertTrue(client.checkedToolResult(mapper.readTree("{\"content\":[{\"type\":\"text\",\"text\":\"synthetic\"}]}")).has("content"));
    }
}
