package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict normalization of structured stock-value rows for Mind enrichment.
 * No network, persistence, timestamp inference, or trade decisions. Unknown
 * layouts fail closed until validated against real provider evidence.
 */
final class TrendlyneNumericBatch {
    private TrendlyneNumericBatch() {}

    record Metric(String stockCode, String parameter, BigDecimal value) {}

    static List<Metric> normalize(JsonNode payload, TrendlyneRequestPlanner.Batch batch) {
        if (batch == null) throw new IllegalArgumentException("Missing requested batch");
        // Reuse the existing typed request validation for limits and identifiers.
        TrendlyneToolRequest.stockValues(batch.stocks(), batch.parameters());
        if (payload == null || payload.isNull() || failed(payload)) return List.of();
        JsonNode rows = payload;
        if (payload.isObject() && payload.has("data")) {
            rows = payload.path("data");
            if (!rows.isArray() && !rows.isObject()) return List.of();
        }
        List<JsonNode> candidates = new ArrayList<>();
        if (rows.isArray()) rows.forEach(candidates::add);
        else if (rows.isObject()) candidates.add(rows);
        else return List.of();

        Set<String> requested = new HashSet<>(batch.stocks());
        Map<String, JsonNode> uniqueRows = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (JsonNode row : candidates) {
            if (!row.isObject()) continue;
            var nse = row.path("nse_code");
            var stock = row.path("stock_code");
            if (nse.isTextual() && stock.isTextual() && !nse.asText().equals(stock.asText())) {
                if (requested.contains(nse.asText())) ambiguous.add(nse.asText());
                if (requested.contains(stock.asText())) ambiguous.add(stock.asText());
                continue;
            }
            String code = nse.isTextual() ? nse.asText() : stock.isTextual() ? stock.asText() : "";
            if (!requested.contains(code)) continue;
            if (failed(row) || uniqueRows.putIfAbsent(code, row) != null) ambiguous.add(code);
        }
        List<Metric> result = new ArrayList<>();
        for (String code : new java.util.LinkedHashSet<>(batch.stocks())) {
            if (ambiguous.contains(code)) continue;
            JsonNode row = uniqueRows.get(code);
            if (row == null) continue;
            for (String parameter : new java.util.LinkedHashSet<>(batch.parameters())) {
                JsonNode value = row.path(parameter);
                if (value.isNumber() && (!value.isFloatingPointNumber() || value.isBigDecimal() || Double.isFinite(value.doubleValue()))) {
                    result.add(new Metric(code, parameter, value.decimalValue()));
                }
            }
        }
        return List.copyOf(result);
    }

    private static boolean failed(JsonNode row) {
        return row.path("isError").asBoolean(false) || row.hasNonNull("error")
            || "error".equalsIgnoreCase(row.path("status").asText())
            || "failed".equalsIgnoreCase(row.path("status").asText());
    }
}
