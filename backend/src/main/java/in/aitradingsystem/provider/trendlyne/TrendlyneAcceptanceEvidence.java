package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** Shared, strict acceptance parser; no raw response retention or logging. */
final class TrendlyneAcceptanceEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private TrendlyneAcceptanceEvidence() {}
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
