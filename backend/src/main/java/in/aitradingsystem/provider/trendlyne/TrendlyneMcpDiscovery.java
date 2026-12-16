package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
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
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TrendlyneMcpDiscovery.class);
    private static final Set<String> VERSIONS =
        Set.of("2025-03-26", "2025-06-18", "2025-11-25");
    private static final int MAX_PAGES = 10;
    private static final int MAX_BODY = 2_000_000;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = buildClient();

    // Match the successful captured urllib MCP transport (HTTP/1.1).
    // TLS verification, bounded reads and redirect rejection remain unchanged.
    static HttpClient buildClient() {
        return HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public record Catalog(String protocolVersion, List<String> tools) {}
    public enum Failure { INVALID_ENDPOINT, HTTP_FAILURE, PROTOCOL_FAILURE, INTERRUPTED, TOOL_UNAVAILABLE, TOOL_SCHEMA_MISMATCH, TOOL_ERROR, BUDGET_EXHAUSTED }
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

    private record Exchange(Catalog catalog, JsonNode toolResult) {}

    public Catalog discover(String configuredUrl) {
        return exchange(configuredUrl, null).catalog();
    }

    /** One explicit read-only request. The caller must reserve the budget atomically
     * against actual account usage before invoking; this check alone is not a ledger.
     * No retries or persistence are performed here.
     */
    JsonNode call(String configuredUrl, TrendlyneToolRequest tool, TrendlyneRequestPlanner.Budget budget) {
        if (tool == null || budget == null || budget.available() < 1)
            throw new DiscoveryException(Failure.BUDGET_EXHAUSTED);
        return exchange(configuredUrl, tool).toolResult();
    }

    private Exchange exchange(String configuredUrl, TrendlyneToolRequest toolRequest) {
        URI uri = endpoint(configuredUrl);
        String phase = "INITIALIZE";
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
            phase = "INITIALIZED_NOTIFICATION";
            send(uri, request("notifications/initialized", null), session, version);
            phase = "TOOLS_LIST";
            List<String> names = new ArrayList<>();
            JsonNode requestedSchema = null;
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
                    if (toolRequest != null && name.equals(toolRequest.name())) {
                        if (requestedSchema != null) throw new DiscoveryException(Failure.TOOL_SCHEMA_MISMATCH);
                        requestedSchema = tool.path("inputSchema");
                    }
                }
                cursor = payload.path("nextCursor").asText("");
                if (cursor.isEmpty()) {
                    Catalog catalog = new Catalog(version, List.copyOf(names));
                    if (toolRequest == null) return new Exchange(catalog, null);
                    if (!names.contains(toolRequest.name())) throw new DiscoveryException(Failure.TOOL_UNAVAILABLE);
                    phase = "TOOL_SCHEMA";
                    verifyToolSchema(toolRequest, requestedSchema);
                    phase = "TOOL_CALL";
                    int callId = MAX_PAGES + 2;
                    ObjectNode rpc = toolCall(toolRequest, callId);
                    JsonNode toolResult = result(send(uri, rpc, session, version), callId);
                    return new Exchange(catalog, checkedToolResult(toolResult));
                }
                if (!cursors.add(cursor)) throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
            }
            throw new DiscoveryException(Failure.PROTOCOL_FAILURE);
        } catch (DiscoveryException ex) {
            LOG.warn("Trendlyne MCP diagnostic phase={} reason={}", phase, ex.reason());
            throw ex;
        }
        catch (InterruptedException ex) {
            LOG.warn("Trendlyne MCP diagnostic phase={} reason=INTERRUPTED", phase);
            Thread.currentThread().interrupt();
            throw new DiscoveryException(Failure.INTERRUPTED);
        } catch (Exception ex) {
            LOG.warn("Trendlyne MCP diagnostic phase={} reason={}", phase, transportReason(ex));
            throw new DiscoveryException(Failure.HTTP_FAILURE);
        }
    }

    /** Fixed classification only: never log exception messages, URLs, headers,
     * stack traces or provider bodies (the URL includes a credential). */
    static String transportReason(Throwable failure) {
        for (int depth=0; failure!=null && depth<8; depth++, failure=failure.getCause()) {
            if (failure instanceof javax.net.ssl.SSLHandshakeException) return "TLS_HANDSHAKE_FAILURE";
            if (failure instanceof javax.net.ssl.SSLException) return "TLS_FAILURE";
            if (failure instanceof java.net.http.HttpConnectTimeoutException) return "CONNECT_TIMEOUT";
            if (failure instanceof java.net.http.HttpTimeoutException
                || failure instanceof java.util.concurrent.TimeoutException) return "RESPONSE_TIMEOUT";
            if (failure instanceof java.net.UnknownHostException
                || failure instanceof java.nio.channels.UnresolvedAddressException) return "DNS_FAILURE";
            if (failure instanceof java.net.ConnectException) return "CONNECT_FAILURE";
            if (failure instanceof com.fasterxml.jackson.core.JsonProcessingException) return "JSON_DECODE_FAILURE";
            if (failure instanceof DiscoveryException ex) return ex.reason().name();
            if (failure instanceof java.io.EOFException) return "UNEXPECTED_EOF";
        }
        return "TRANSPORT_OR_DECODE_FAILURE";
    }

    /** Fail closed when the live catalog disagrees with the documented request contract. */
    void verifyToolSchema(TrendlyneToolRequest tool, JsonNode schema) {
        if (schema == null || !"object".equals(schema.path("type").asText())
            || !schema.path("properties").isObject())
            throw new DiscoveryException(Failure.TOOL_SCHEMA_MISMATCH);
        JsonNode properties = schema.path("properties");
        ObjectNode arguments = tool.arguments();
        var fields = arguments.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!matchesArgument(field.getValue(), properties.path(field.getKey()), 0))
                throw new DiscoveryException(Failure.TOOL_SCHEMA_MISMATCH);
        }
        if (schema.has("required") && !schema.path("required").isArray())
            throw new DiscoveryException(Failure.TOOL_SCHEMA_MISMATCH);
        for (JsonNode required : schema.path("required")) {
            if (!required.isTextual() || !arguments.has(required.asText()))
                throw new DiscoveryException(Failure.TOOL_SCHEMA_MISMATCH);
        }
    }

    /** Bounded support for the scalar/array subset used by typed read-only tools.
     * Unknown validation keywords fail closed; metadata never authorizes a call. */
    private static boolean matchesArgument(JsonNode value, JsonNode spec, int depth) {
        if (depth > 8 || !spec.isObject()) return false;
        var allowed = Set.of("type","items","minItems","maxItems","enum","const","anyOf","oneOf",
            "title","description","default","examples","deprecated","readOnly","writeOnly",
            "minLength","maxLength","minimum","maximum","uniqueItems");
        var keys = spec.fieldNames();
        while (keys.hasNext()) if (!allowed.contains(keys.next())) return false;
        boolean typed = spec.has("type");
        if (typed) {
            var type = spec.path("type");
            if (type.isTextual()) {
                if (!matchesType(value,type.asText())) return false;
            } else if (type.isArray() && !type.isEmpty()) {
                boolean matched = false;
                for (var t : type) {
                    if (!t.isTextual()) return false;
                    matched |= matchesType(value,t.asText());
                }
                if (!matched) return false;
            } else return false;
        }
        boolean composed = false;
        for (String keyword : List.of("anyOf","oneOf")) {
            if (!spec.has(keyword)) continue;
            composed = true;
            var options = spec.path(keyword);
            if (!options.isArray() || options.isEmpty() || options.size() > 32) return false;
            int matches = 0;
            for (var option : options) if (matchesArgument(value,option,depth+1)) matches++;
            if (matches == 0 || ("oneOf".equals(keyword) && matches != 1)) return false;
        }
        if (!typed && !composed && !spec.has("enum") && !spec.has("const")) return false;
        if (spec.has("const") && !spec.path("const").equals(value)) return false;
        if (spec.has("enum")) {
            var options = spec.path("enum");
            if (!options.isArray() || options.isEmpty()) return false;
            boolean found = false;
            for (var option : options) found |= option.equals(value);
            if (!found) return false;
        }
        if (value.isArray()) {
            // A directly declared array must describe its items. Composed branches
            // validate their own items; sibling constraints still apply.
            if (typed && !composed && !spec.has("items")) return false;
            if (spec.has("items")) for (var item : value) {
                var items = spec.path("items");
                // The live Trendlyne stock-value catalog advertises items: {}.
                // Our typed request builder supplies bounded string identifiers;
                // accept only those strings under the unconstrained item schema.
                if (items.isObject() && items.isEmpty()) {
                    if (!item.isTextual() || !item.asText().matches("[A-Za-z0-9_.&-]{1,128}"))
                        return false;
                } else if (!matchesArgument(item,items,depth+1)) return false;
            }
            if (!boundedSize(spec,"minItems",value.size(),true)
                    || !boundedSize(spec,"maxItems",value.size(),false)) return false;
            if (spec.has("uniqueItems")) {
                if (!spec.path("uniqueItems").isBoolean()) return false;
                if (spec.path("uniqueItems").asBoolean()) {
                    var unique = new HashSet<JsonNode>();
                    for (var item : value) if (!unique.add(item)) return false;
                }
            }
        }
        if (value.isTextual()) {
            int len = value.asText().codePointCount(0,value.asText().length());
            if (!boundedSize(spec,"minLength",len,true)
                    || !boundedSize(spec,"maxLength",len,false)) return false;
        }
        if (value.isNumber()) {
            for (String key : List.of("minimum","maximum")) if (spec.has(key)) {
                if (!spec.path(key).isNumber()) return false;
                int cmp = value.decimalValue().compareTo(spec.path(key).decimalValue());
                if ("minimum".equals(key) ? cmp<0 : cmp>0) return false;
            }
        }
        return true;
    }

    private static boolean matchesType(JsonNode value, String type) {
        return switch (type) {
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "array" -> value.isArray();
            case "null" -> value.isNull();
            case "boolean" -> value.isBoolean();
            default -> false;
        };
    }

    private static boolean boundedSize(JsonNode spec, String key, int size, boolean minimum) {
        if (!spec.has(key)) return true;
        var limit = spec.path(key);
        return limit.isIntegralNumber() && limit.canConvertToInt() && limit.asInt()>=0
            && (minimum ? size>=limit.asInt() : size<=limit.asInt());
    }

    ObjectNode toolCall(TrendlyneToolRequest tool, int id) {
        ObjectNode rpc = request("tools/call", id);
        ObjectNode params = rpc.putObject("params").put("name", tool.name());
        params.set("arguments", tool.arguments());
        return rpc;
    }

    JsonNode checkedToolResult(JsonNode result) {
        if (result == null || result.path("isError").asBoolean(false)
            || (!result.path("content").isArray() && !result.path("structuredContent").isObject()))
            throw new DiscoveryException(Failure.TOOL_ERROR);
        return result;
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
        Integer id = body.has("id") ? body.path("id").asInt() : null;
        var future = http.sendAsync(req.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(),
            info -> new BoundedBody(MAX_BODY, info.headers().firstValue("Content-Type").orElse("")
                .contains("text/event-stream") && id != null ? id : null));
        try {
            var response = future.get(25, TimeUnit.SECONDS);
            if (response.statusCode()<200 || response.statusCode()>=300) {
                LOG.warn("Trendlyne MCP diagnostic upstream_http_status={}", response.statusCode());
                throw new DiscoveryException(Failure.HTTP_FAILURE);
            }
            return response;
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    /** Limit bytes before allocation and close a stream once the requested SSE response arrives. */
    static final class BoundedBody implements HttpResponse.BodySubscriber<String> {
        private final int limit;
        private final Integer sseId;
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final StringBuilder event = new StringBuilder();
        private final ObjectMapper json = new ObjectMapper();
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        BoundedBody(int limit, Integer sseId) { this.limit = limit; this.sseId = sseId; }
        @Override public CompletionStage<String> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription s) {
            if (subscription != null) { s.cancel(); return; }
            subscription = s;
            s.request(1);
        }
        @Override public void onNext(List<ByteBuffer> items) {
            if (result.isDone()) return;
            try {
                for (ByteBuffer item : items) {
                    while (item.hasRemaining()) {
                        if (data.size() >= limit) throw new IllegalStateException();
                        byte b = item.get();
                        data.write(b);
                        if (sseId != null && acceptByte(b)) {
                            result.complete(data.toString(StandardCharsets.UTF_8));
                            subscription.cancel();
                            return;
                        }
                    }
                }
                subscription.request(1);
            } catch (Exception e) {
                result.completeExceptionally(new DiscoveryException(Failure.HTTP_FAILURE));
                subscription.cancel();
            }
        }
        private boolean acceptByte(byte b) throws Exception {
            if (b != '\n') { line.write(b); return false; }
            String text = line.toString(StandardCharsets.UTF_8);
            line.reset();
            if (text.endsWith("\r")) text = text.substring(0, text.length()-1);
            if (text.startsWith("data:")) event.append(text.substring(5).stripLeading()).append('\n');
            else if (text.isEmpty() && !event.isEmpty()) {
                JsonNode node = json.readTree(event.toString());
                event.setLength(0);
                return node != null && node.path("id").isIntegralNumber() && node.path("id").asInt()==sseId;
            }
            return false;
        }
        @Override public void onError(Throwable t) {
            result.completeExceptionally(new DiscoveryException(Failure.HTTP_FAILURE));
        }
        @Override public void onComplete() {
            result.complete(data.toString(StandardCharsets.UTF_8));
        }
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
