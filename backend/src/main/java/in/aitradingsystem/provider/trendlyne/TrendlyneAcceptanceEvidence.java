package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** Shared, strict acceptance parser; no raw response retention or logging. */
final class TrendlyneAcceptanceEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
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
        try {
            if (envelope.path("structuredContent").isObject())
                return checkedPayload(envelope.path("structuredContent"));
            for (JsonNode item : envelope.path("content")) {
                if (!"text".equals(item.path("type").asText()) || !item.path("text").isTextual()) continue;
                String text = item.path("text").asText();
                JsonNode value;
                try { value = JSON.readTree(text); }
                catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    if (TrendlyneNumericBatch.isMarkdownTable(text)) return JSON.getNodeFactory().textNode(text);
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
