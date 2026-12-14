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

    private static final class Subscription implements java.util.concurrent.Flow.Subscription {
        boolean cancelled;
        public void request(long n) {}
        public void cancel() { cancelled = true; }
    }
    @Test void rejectsOversizedResponseBeforeBufferingIt() {
        var sub = new TrendlyneMcpDiscovery.BoundedBody(4, null);
        var control = new Subscription();
        sub.onSubscribe(control);
        sub.onNext(java.util.List.of(java.nio.ByteBuffer.wrap(new byte[5])));
        assertTrue(control.cancelled);
        assertTrue(sub.getBody().toCompletableFuture().isCompletedExceptionally());
    }
    @Test void completesSseAtMatchingResponseEvenWithoutEof() {
        var sub = new TrendlyneMcpDiscovery.BoundedBody(2000, 2);
        var control = new Subscription();
        sub.onSubscribe(control);
        String message = "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}\r\n\r\n";
        byte[] bytes = message.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        sub.onNext(java.util.List.of(java.nio.ByteBuffer.wrap(bytes, 0, 10)));
        assertFalse(sub.getBody().toCompletableFuture().isDone());
        sub.onNext(java.util.List.of(java.nio.ByteBuffer.wrap(bytes, 10, bytes.length - 10)));
        assertTrue(control.cancelled);
        assertEquals(message, sub.getBody().toCompletableFuture().join());
    }
}
