package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read-only MCP catalog adapter for authorized individual research.
 * No scheduler, trading hooks, storage of provider data or public HTTP endpoint.
 * The caller supplies the credential from the approved runtime secret mechanism.
 */
public final class TrendlyneMcpDiscovery {
    private static final Set<String> VERSIONS =
        Set.of("2025-03-26", "2025-06-18", "2025-11-25");
    private static final int MAX_PAGES = 10;
    private static final int MAX_BODY = 2_000_000;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    public record Catalog(String protocolVersion, List<String> tools) {}
    public enum Failure { INVALID_ENDPOINT, HTTP_FAILURE, PROTOCOL_FAILURE, INTERRUPTED }
    public static final class DiscoveryException extends RuntimeException {
        private final Failure reason;
        DiscoveryException(Failure reason) { super(reason.name()); this.reason = reason; }
        public Failure reason() { return reason; }
    }

    static URI endpoint(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equals(uri.getScheme()) || !"mcp.trendlyne.com".equals(uri.getHost())
                || uri.getUserInfo()!=null || uri.getFragment()!=null || uri.getPort()!=-1
                || !Set.of("/mcp", "/mcp/").contains(uri.getPath())
                || uri.getRawQuery()==null || !uri.getRawQuery().matches("token=[A-Za-z0-9_-]{16,256}"))
                throw new DiscoveryException(Failure.INVALID_ENDPOINT);
            return uri;
        } catch (RuntimeException ex) { throw new DiscoveryException(Failure.INVALID_ENDPOINT); }
    }

    public Catalog discover(String configuredUrl) {
        URI uri = endpoint(configuredUrl);
        try {
            ObjectNode init = request("initialize", 1);
            ObjectNode params = init.putObject("params");
            params.put("protocolVersion", "2025-03-26");
            params.putObject("capabilities");
            params.putObject("clientInfo").put("name", "minttick-personal").put("version", "0.1");
            var first = send(uri, init, null, null);
            String version = result(first, 1).path("protocolVersion").asText();
            if (!VERSIONS.contains(version)) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
            String session = first.headers().firstValue("Mcp-Session-Id").orElse(null);
            send(uri, request("notifications/initialized", null), session, version);
            List<String> names = new ArrayList<>();
            Set<String> cursors = new HashSet<>();
            String cursor = null;
            for (int i=0; i<MAX_PAGES; i++) {
                int id = i+2;
                ObjectNode list = request("tools/list", id);
                ObjectNode args = list.putObject("params");
                if (cursor != null) args.put("cursor", cursor);
                JsonNode payload = result(send(uri, list, session, version), id);
                JsonNode tools = payload.path("tools");
                if (!tools.isArray()) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
                for (JsonNode tool : tools) {
                    String name = tool.path("name").asText();
                    if (name.isBlank()) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
                    names.add(name);
                }
                cursor = payload.path("nextCursor").asText("");
                if (cursor.isEmpty()) return new Catalog(version, List.copyOf(names));
                if (!cursors.add(cursor)) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
            }
            throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
        } catch (DiscoveryException ex) { throw ex; }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException(Failure.INTERRUPTED);
        } catch (Exception ex) { throw new DiscoveryException(Failure.HTTP_FAILURE); }
    }

    private ObjectNode request(String method, Integer id) {
        ObjectNode req = mapper.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        if (id != null) req.put("id", id);
        return req;
    }

    private HttpResponse<String> send(URI uri, ObjectNode body, String session, String version)
        throws Exception {
        var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream");
        if (session != null) req.header("Mcp-Session-Id", session);
        if (version != null) req.header("MCP-Protocol-Version", version);
        var response = http.send(req.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(),
            HttpResponse.BodyHandlers.ofString());
        if (response.statusCode()<200 || response.statusCode()>=300 || response.body().length()>MAX_BODY)
            throw new DiscoveryException(Failure.HTTP_FAILURE);
        return response;
    }

    private JsonNode result(HttpResponse<String> response, int id) throws Exception {
        return parseResult(response.body(), response.headers().firstValue("Content-Type").orElse(""), id);
    }

    JsonNode parseResult(String body, String contentType, int id) throws Exception {
        if (contentType.contains("text/event-stream")) {
            StringBuilder event = new StringBuilder();
            for (String line : (body + "\n\n").split("\\R", -1)) {
                if (line.startsWith("data:")) event.append(line.substring(5).stripLeading()).append('\n');
                else if (line.isEmpty() && !event.isEmpty()) {
                    JsonNode node = mapper.readTree(event.toString());
                    if (node != null && node.path("id").isIntegralNumber() && node.path("id").asInt()==id)
                        return checked(node, id);
                    event.setLength(0);
                }
            }
            throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
        }
        if (!contentType.contains("application/json")) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
        return checked(mapper.readTree(body), id);
    }

    private JsonNode checked(JsonNode node, int id) {
        if (node == null || !"2.0".equals(node.path("jsonrpc").asText())
            || !node.path("id").isIntegralNumber() || node.path("id").asInt()!=id
            || node.has("error") || !node.path("result").isObject())
            throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
        return node.path("result");
    }
}
