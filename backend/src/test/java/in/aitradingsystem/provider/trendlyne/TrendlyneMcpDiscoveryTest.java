package in.aitradingsystem.provider.trendlyne;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneMcpDiscoveryTest {
    private final TrendlyneMcpDiscovery discovery = new TrendlyneMcpDiscovery();

    @Test void acceptsExactProviderEndpoint() {
        assertEquals("mcp.trendlyne.com", TrendlyneMcpDiscovery.endpoint(
            "https://mcp.trendlyne.com/mcp/?token=synthetic_test_only_1234").getHost());
    }

    @Test void rejectsUnsafeEndpointsWithoutExposingValue() {
        for (String value : new String[] {"http://mcp.trendlyne.com/mcp/?token=synthetic_test_only_1234",
                "https://mcp.trendlyne.com.evil.invalid/mcp/?token=synthetic_test_only_1234",
                "https://mcp.trendlyne.com/mcp/?token=synthetic_test_only_1234&extra=1",
                "https://mcp.trendlyne.com:444/mcp/?token=synthetic_test_only_1234",
                "https://other.invalid/mcp/", ""}) {
            var error = assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
                () -> TrendlyneMcpDiscovery.endpoint(value));
            assertEquals("INVALID_ENDPOINT", error.getMessage());
            assertNull(error.getCause());
        }
    }

    @Test void parsesJsonResult() throws Exception {
        var result = discovery.parseResult(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"stock_lookup\"}]}}",
            "application/json", 2);
        assertEquals("stock_lookup", result.path("tools").get(0).path("name").asText());
    }

    @Test void parsesSseAndIgnoresUnrelatedNotifications() throws Exception {
        var result = discovery.parseResult(
            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\n\n"
            + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\n"
            + "data: \"result\":{\"tools\":[]}}\n\n", "text/event-stream", 2);
        assertTrue(result.path("tools").isArray());
    }

    @Test void rejectsRpcErrorAndWrongId() {
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () -> discovery.parseResult(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32603,\"message\":\"internal\"}}",
            "application/json", 2));
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () -> discovery.parseResult(
            "{\"jsonrpc\":\"2.0\",\"id\":9,\"result\":{}}", "application/json", 2));
    }
}
