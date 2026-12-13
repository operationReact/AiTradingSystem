package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;

/**
 * FLATTRADE Pi V2 account-read transport. No live-order endpoints are exposed.
 * Callers must enforce owner identity, session lifetime and broker permissions.
 */
public final class FlattradePiClient {
    private static final String AUTH = "https://authapi.flattrade.in/trade/apitoken";
    private static final String API = "https://piconnect.flattrade.in/PiConnectAPI/";
    private final ObjectMapper json;
    private final Transport transport;

    @FunctionalInterface
    interface Transport {
        String post(String url, String body) throws IOException, InterruptedException;
    }

    public FlattradePiClient(ObjectMapper json) {
        this(json, httpTransport());
    }

    FlattradePiClient(ObjectMapper json, Transport transport) {
        this.json = Objects.requireNonNull(json);
        this.transport = Objects.requireNonNull(transport);
    }

    public static final class ProviderFailure extends RuntimeException {
        public ProviderFailure(String code) { super(code); }
    }

    public record Session(String client, String token) {
        @Override public String toString() { return "FlattradeSession[redacted]"; }
    }

    public enum AccountRead {
        FUNDS("Limits", false), HOLDINGS("Holdings", true),
        POSITIONS("PositionBook", false), ORDERS("OrderBook", false),
        TRADES("TradeBook", false);
        private final String endpoint;
        private final boolean delivery;
        AccountRead(String endpoint, boolean delivery) {
            this.endpoint = endpoint;
            this.delivery = delivery;
        }
    }

    public URI authorizationUrl(String apiKey) {
        require(apiKey, 1024);
        return URI.create("https://auth.flattrade.in/?app_key=" + encode(apiKey));
    }

    public Session exchange(String apiKey, String secret, String requestCode, String expectedClient) {
        require(apiKey, 1024);
        require(secret, 4096);
        require(requestCode, 2048);
        require(expectedClient, 128);
        var payload = json.createObjectNode()
            .put("api_key", apiKey)
            .put("request_code", requestCode)
            .put("api_secret", digest(apiKey + requestCode + secret));
        JsonNode response = post(AUTH, payload.toString());
        String client = response.path("client").asText("");
        String token = response.path("token").asText("");
        // Only fixed internal categories leave this method; provider text,
        // returned account identifiers and token material never enter logs.
        if (!authSucceeded(response)) {
            throw new ProviderFailure(classifyAuthRejection(response));
        }
        if (!expectedClient.equals(client)) {
            throw new ProviderFailure("FLATTRADE_AUTH_ACCOUNT_MISMATCH");
        }
        if (token.isBlank() || token.length() > 16384) {
            throw new ProviderFailure("FLATTRADE_AUTH_TOKEN_INVALID");
        }
        return new Session(client, token);
    }

    /**
     * Pi documentation uses status; the official Python token generator reads stat.
     * Require an explicit success, reject contradictory fields, and retain the
     * configured owner and nonempty token checks in exchange().
     */
    static boolean authSucceeded(JsonNode response) {
        if (!response.isObject()) return false;
        boolean hasStatus = response.has("status");
        boolean hasStat = response.has("stat");
        if (!hasStatus && !hasStat) return false;
        if (hasStatus && !"Ok".equals(response.path("status").asText())) return false;
        if (hasStat && !"Ok".equals(response.path("stat").asText())) return false;
        // An explicit provider error must not be treated as a success.
        if (response.hasNonNull("error")) return false;
        JsonNode message = response.path("emsg");
        return message.isMissingNode() || message.isNull()
            || (message.isTextual() && message.asText().isBlank());
    }

    /** Classify only fixed categories; never persist, log or reflect broker text. */
    static String classifyAuthRejection(JsonNode response) {
        String message = response.path("emsg").asText("").toLowerCase(java.util.Locale.ROOT);
        if (message.length() > 2048) return "FLATTRADE_AUTH_REJECTED";
        if (message.contains("ip address") || message.contains("static ip")
                || message.contains("ip not") || message.contains("ip mismatch")
                || message.contains("invalid ip") || message.contains("unauthorized ip"))
            return "FLATTRADE_AUTH_IP_REJECTED";
        if (message.contains("undertaking") || message.contains("esign") || message.contains("e-sign"))
            return "FLATTRADE_AUTH_UNDERTAKING_REQUIRED";
        if (message.contains("request code") || message.contains("request_code")
                || message.contains("request token") || message.contains("request_token"))
            return "FLATTRADE_AUTH_REQUEST_CODE_REJECTED";
        if (message.contains("api secret") || message.contains("api_secret")
                || message.contains("hash mismatch") || message.contains("invalid hash"))
            return "FLATTRADE_AUTH_SECRET_REJECTED";
        if (message.contains("api key") || message.contains("api_key") || message.contains("apikey"))
            return "FLATTRADE_AUTH_KEY_REJECTED";
        if (message.contains("inactive") || message.contains("suspended") || message.contains("disabled"))
            return "FLATTRADE_AUTH_ACCESS_RESTRICTED";
        return "FLATTRADE_AUTH_REJECTED";
    }

    public JsonNode read(Session session, AccountRead read) {
        Objects.requireNonNull(session);
        Objects.requireNonNull(read);
        require(session.client(), 128);
        require(session.token(), 16384);
        // The documented Pi account endpoints take jData and jKey in the
        // POST body (not URL parameters), with JSON content type.
        if (!session.client().matches("[A-Za-z0-9_-]+")
                || !session.token().matches("[A-Za-z0-9._~+/-]+=*")) {
            throw new ProviderFailure("FLATTRADE_INVALID_SESSION");
        }
        var data = json.createObjectNode().put("uid", session.client()).put("actid", session.client());
        if (read.delivery) data.put("prd", "C");
        JsonNode response = post(API + read.endpoint, "jData=" + data + "&jKey=" + session.token());
        if (response.isArray() && read != AccountRead.FUNDS) {
            for (JsonNode row : response) {
                if (!row.isObject() || (row.has("stat") && !"Ok".equals(row.path("stat").asText()))) {
                    throw new ProviderFailure("FLATTRADE_READ_REJECTED");
                }
            }
            return read == AccountRead.HOLDINGS ? enrichHoldings(session, response) : response;
        }
        // PositionBook documents this exact no-data response. Only normalize it
        // after a separate successful Limits read confirms the same session.
        // Never normalize other errors (including expired sessions).
        if (read == AccountRead.POSITIONS && isEmptyPositionBook(response)) {
            read(session, AccountRead.FUNDS);
            return json.createArrayNode();
        }
        if (read == AccountRead.FUNDS && response.isObject()
                && "Ok".equals(response.path("stat").asText())) {
            return response;
        }
        // Do not turn a provider error or unknown shape into a zero balance.
        throw new ProviderFailure("FLATTRADE_READ_REJECTED");
    }

    private static boolean isEmptyPositionBook(JsonNode response) {
        return response.isObject()
            && "Not_Ok".equals(response.path("stat").asText())
            && !response.hasNonNull("error")
            && "Error Occurred : 5 \"no data\"".equalsIgnoreCase(response.path("emsg").asText().trim());
    }

    // Holdings do not include a documented LTP. Fetch only the owner's own
    // held instruments using the read-only GetQuotes endpoint. Limit latency
    // and request count; a missing quote must remain unavailable, not zero.
    private JsonNode enrichHoldings(Session session, JsonNode holdings) {
        var result = json.createArrayNode();
        long start = System.nanoTime();
        int requests = 0;
        var quotes = new java.util.HashMap<String, java.util.Optional<java.math.BigDecimal>>();
        for (JsonNode row : holdings) {
            var item = ((com.fasterxml.jackson.databind.node.ObjectNode) row).deepCopy();
            item.remove(java.util.List.of("lp", "quantity", "holdingvalue", "average_price"));
            java.math.BigDecimal quantity = valuationQuantity(row);
            if (quantity != null) item.put("quantity", quantity);
            var average = decimal(row.get("upldprc"));
            if (average != null && average.signum() >= 0) item.put("average_price", average);
            JsonNode symbols = row.path("exch_tsym");
            JsonNode selected = null;
            if (symbols.isArray() && !symbols.isEmpty()) {
                selected = symbols.get(0);
                for (JsonNode symbol : symbols) {
                    if ("NSE".equals(symbol.path("exch").asText())) {
                        selected = symbol;
                        break;
                    }
                }
            }
            if (quantity != null && selected != null && selected.isObject()) {
                String exch = selected.path("exch").asText("");
                String token = selected.path("token").asText("");
                if (("NSE".equals(exch) || "BSE".equals(exch)) && token.matches("[0-9]{1,16}")) {
                    String key = exch + ":" + token;
                    if (!quotes.containsKey(key) && requests < 10
                            && System.nanoTime() - start < Duration.ofSeconds(2).toNanos()) {
                        requests++;
                        quotes.put(key, quote(session, exch, token));
                    }
                    var price = quotes.getOrDefault(key, java.util.Optional.empty());
                    price.ifPresent(p -> {
                        item.put("lp", p);
                        item.put("holdingvalue", quantity.multiply(p));
                    });
                }
            }
            result.add(item);
        }
        return result;
    }

    private java.util.Optional<java.math.BigDecimal> quote(Session session, String exch, String token) {
        try {
            var data = json.createObjectNode().put("uid", session.client())
                .put("exch", exch).put("token", token);
            JsonNode response = post(API + "GetQuotes", "jData=" + data + "&jKey=" + session.token());
            if (!response.isObject() || !"Ok".equals(response.path("stat").asText())
                    || !exch.equals(response.path("exch").asText())
                    || !token.equals(response.path("token").asText())) return java.util.Optional.empty();
            var price = decimal(response.get("lp"));
            return price != null && price.signum() > 0
                ? java.util.Optional.of(price) : java.util.Optional.empty();
        } catch (ProviderFailure unavailable) {
            return java.util.Optional.empty();
        }
    }

    // Pi's documented valuation quantity differs from the sellable quantity:
    // btst + hold + broker collateral + unpledged + beneficiary +
    // max(non-POA, DP) - used. Omitted optional components are absent;
    // explicitly malformed or negative components must not yield a value.
    private static java.math.BigDecimal valuationQuantity(JsonNode row) {
        var hold = decimal(row.get("holdqty"));
        if (hold == null || hold.signum() < 0) return null;
        var values = new java.util.HashMap<String, java.math.BigDecimal>();
        for (String field : java.util.List.of("btstqty", "brkcolqty", "unplgdqty", "benqty",
                "npoadqty", "dpqty", "usedqty")) {
            var value = row.has(field) ? decimal(row.get(field)) : java.math.BigDecimal.ZERO;
            if (value == null || value.signum() < 0) return null;
            values.put(field, value);
        }
        var total = hold.add(values.get("btstqty")).add(values.get("brkcolqty"))
            .add(values.get("unplgdqty")).add(values.get("benqty"))
            .add(values.get("npoadqty").max(values.get("dpqty"))).subtract(values.get("usedqty"));
        return total.signum() >= 0 ? total : null;
    }

    private static java.math.BigDecimal decimal(JsonNode value) {
        if (value == null || !(value.isNumber() || value.isTextual())) return null;
        String raw = value.asText().trim();
        if (!raw.matches("-?[0-9]{1,18}(\\.[0-9]{1,12})?")) return null;
        return new java.math.BigDecimal(raw);
    }

    private JsonNode post(String url, String body) {
        try {
            JsonNode result = json.readTree(transport.post(url, body));
            if (result == null || result.isNull()) throw new ProviderFailure("FLATTRADE_INVALID_RESPONSE");
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ProviderFailure("FLATTRADE_TRANSPORT_INTERRUPTED");
        } catch (IOException failure) {
            // Never propagate provider bodies, request codes, tokens or secrets.
            throw new ProviderFailure("FLATTRADE_TRANSPORT_UNAVAILABLE");
        }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void require(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ProviderFailure("FLATTRADE_INVALID_INPUT");
        }
    }

    private static Transport httpTransport() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return (url, body) -> {
            var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderFailure("FLATTRADE_HTTP_REJECTED");
            }
            return response.body();
        };
    }
}
