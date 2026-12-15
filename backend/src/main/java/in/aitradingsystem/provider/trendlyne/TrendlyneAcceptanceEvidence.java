package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** Shared, strict acceptance parser; no raw response retention or logging. */
final class TrendlyneAcceptanceEvidence {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private TrendlyneAcceptanceEvidence() {}
    private static final TrendlyneRequestPlanner.Batch PROBE =
        new TrendlyneRequestPlanner.Batch(List.of("INFY"),List.of("roea"));

    static boolean containsRequestedMetric(JsonNode result) {
        return !TrendlyneNumericBatch.normalize(result,PROBE).isEmpty();
    }

    static boolean numericTable(String table) {
        return table != null && containsRequestedMetric(JSON.getNodeFactory().textNode(table));
    }

    static JsonNode payload(JsonNode envelope) {
        if (envelope == null || envelope.path("isError").asBoolean(false))
            throw new IllegalStateException("Provider reported an error");
        if (envelope.hasNonNull("structuredContent")) {
            // An explicit structured result is authoritative. Never fall back
            // to text if it contains an error or an ambiguous result.
            return unwrap(envelope.path("structuredContent"),0);
        }
        JsonNode candidate = null;
        for (JsonNode item : envelope.path("content")) {
            if (!"text".equals(item.path("type").asText()) || !item.path("text").isTextual()) continue;
            if (item.path("text").asText().isBlank()) continue;
            JsonNode parsed = unwrap(item.path("text"),0);
            if (candidate != null && !candidate.equals(parsed))
                throw new IllegalStateException("Ambiguous provider content");
            candidate = parsed;
        }
        if (candidate == null) throw new IllegalStateException("Unexpected provider result format");
        return candidate;
    }

    /** Standard MCP scalar/list wrapper and serialized JSON text.
     * Bounded nesting, strict decoding, no inference or error suppression. */
    private static JsonNode unwrap(JsonNode value, int depth) {
        checkedPayload(value);
        if (depth > 5) throw new IllegalStateException("Excess provider result nesting");
        if (value.isObject() && value.size()==1 && value.has("result"))
            return unwrap(value.path("result"),depth+1);
        if (value.isTextual()) {
            String text = value.asText();
            if (text.length()>2_000_000) throw new IllegalStateException("Oversized provider payload");
            if (TrendlyneNumericBatch.isMarkdownTable(text)) return value;
            try {
                return unwrap(JSON.readTree(text),depth+1);
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Unexpected provider result format");
            }
        }
        if (value.isObject() || value.isArray()) return value;
        throw new IllegalStateException("Unexpected provider result type");
    }

    private static JsonNode checkedPayload(JsonNode value) {
        if (value == null || value.isNull() || value.path("isError").asBoolean(false)
            || "error".equalsIgnoreCase(value.path("status").asText())
            || "failed".equalsIgnoreCase(value.path("status").asText())
            || value.hasNonNull("error")) throw new IllegalStateException("Provider reported an error");
        return value;
    }
}
