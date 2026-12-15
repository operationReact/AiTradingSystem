package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.Locale;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict normalization of structured and explicitly identified Markdown stock-value rows for Mind enrichment.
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
        if (payload.isTextual()) rows = textRows(payload.asText(),batch);
        else if (payload.isObject() && !payload.has("data")) {
            if (payload.has("markdown") && payload.has("table")) return List.of();
            if (payload.path("markdown").isTextual()) rows = markdownRows(payload.path("markdown").asText(),batch);
            else if (payload.path("table").isTextual()) rows = markdownRows(payload.path("table").asText(),batch);
        }
        if (payload.isObject() && payload.has("data")) {
            rows = payload.path("data");
            if (rows.isTextual()) rows = textRows(rows.asText(),batch);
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

    private static JsonNode textRows(String text, TrendlyneRequestPlanner.Batch batch) {
        if (isMarkdownTable(text)) return markdownRows(text,batch);
        return compactRows(text,batch);
    }

    // Exact labels observed in successful typed stock-value requests and
    // documented parameter search. Never infer tokens by response position.
    private static final Map<String,String> COMPACT_LABELS = Map.of(
        "LTP","currentprice", "ROE Ann. %","roea", "PE TTM","pettm",
        "PBV Adjusted","pbva", "Durability Score","tldurabilitymetric",
        "Total Rev. Ann.","sra", "Day RSI","rsi", "Day MACD","macd",
        "Day MACD Signal Line","macdsignal");

    /** Captured live format: identity lines, blank line, metric blocks
     * separated by --- and symbol:value observations. No fuzzy labels,
     * implicit row order, unit conversion or invented values. */
    private static JsonNode compactRows(String text, TrendlyneRequestPlanner.Batch batch) {
        var empty = JsonNodeFactory.instance.arrayNode();
        if (text == null || text.length() > 2_000_000) return empty;
        String[] lines = text.strip().split("\\R",-1);
        var identities = new java.util.LinkedHashMap<String,com.fasterxml.jackson.databind.node.ObjectNode>();
        int cursor=0;
        while (cursor<lines.length && !lines[cursor].isBlank()) {
            String[] fields = lines[cursor++].split("\\|",-1);
            if (fields.length!=5 || !fields[0].matches("[0-9]+") || fields[1].isBlank()
                || !fields[2].matches("[A-Za-z0-9_.&-]{1,128}")
                || !fields[3].matches("[0-9]{6}")) return empty;
            try { java.time.LocalDate.parse(fields[4]); }
            catch (java.time.format.DateTimeParseException ex) { return empty; }
            if (!batch.stocks().contains(fields[2]) || identities.containsKey(fields[2])) return empty;
            identities.put(fields[2],JsonNodeFactory.instance.objectNode().put("stock_code",fields[2]));
        }
        if (identities.isEmpty() || cursor>=lines.length) return empty;
        var seenMetrics = new HashSet<String>();
        while (cursor<lines.length) {
            while (cursor<lines.length && lines[cursor].isBlank()) cursor++;
            if (cursor==lines.length) break;
            String label = lines[cursor++].strip();
            String token = COMPACT_LABELS.get(label);
            if (token==null && batch.parameters().contains(label)) token=label;
            if (token==null || !batch.parameters().contains(token) || !seenMetrics.add(token)) return empty;
            var seenStocks = new HashSet<String>();
            boolean separated=false;
            while (cursor<lines.length) {
                String line=lines[cursor++].strip();
                if (line.equals("---")) { separated=true; break; }
                if (line.isEmpty()) continue;
                int colon=line.indexOf(':');
                if (colon<=0 || colon!=line.lastIndexOf(':')) return empty;
                String code=line.substring(0,colon).strip();
                String value=line.substring(colon+1).strip();
                var row=identities.get(code);
                if (row==null || !seenStocks.add(code)) return empty;
                if (Set.of("None","null","N/A","-","").contains(value)) continue;
                if (value.length()>128 || !value.matches("[+-]?\\d+(?:\\.\\d+)?")) return empty;
                row.put(token,new BigDecimal(value));
            }
            if (seenStocks.isEmpty() || !separated) return empty;
        }
        if (seenMetrics.isEmpty()) return empty;
        var rows=JsonNodeFactory.instance.arrayNode();
        identities.values().forEach(rows::add);
        return rows;
    }

    /** Only a single rectangular table with explicit stock identifiers and
     * requested metric tokens (or a documented, unambiguous ROE label).
     * Unknown headers, duplicate requested columns, duplicate stocks and units
     * that cannot be identified never yield invented observations. */
    static boolean isMarkdownTable(String text) {
        if (text == null || text.length() > 2_000_000) return false;
        var lines = text.strip().split("\\R", -1);
        if (lines.length < 3) return false;
        var header = cells(lines[0]);
        var rule = cells(lines[1]);
        if (header.length < 2 || header.length != rule.length) return false;
        for (String cell : rule) if (!cell.matches(":?-{3,}:?")) return false;
        return true;
    }

    private static JsonNode markdownRows(String text, TrendlyneRequestPlanner.Batch batch) {
        var empty = JsonNodeFactory.instance.arrayNode();
        if (!isMarkdownTable(text)) return empty;
        var lines = text.strip().split("\\R", -1);
        var header = cells(lines[0]);
        int stockColumn = -1;
        var metricColumns = new java.util.LinkedHashMap<String,Integer>();
        for (int i=0;i<header.length;i++) {
            String label = header[i].toLowerCase(Locale.ROOT);
            if (Set.of("stock","stock code","nse code","nse_code","stock_code","symbol").contains(label)) {
                if (stockColumn >= 0) return empty;
                stockColumn = i;
                continue;
            }
            for (String token : new java.util.LinkedHashSet<>(batch.parameters())) {
                if (label.equals(token.toLowerCase(Locale.ROOT))
                    || ("roea".equals(token) && Set.of("roe annual","roe annual %").contains(label))) {
                    if (metricColumns.putIfAbsent(token,i) != null) return empty;
                }
            }
        }
        if (stockColumn < 0 || metricColumns.isEmpty()) return empty;
        var rows = JsonNodeFactory.instance.arrayNode();
        for (int i=2;i<lines.length;i++) {
            var row = cells(lines[i]);
            if (row.length != header.length) return empty;
            for (String cell : row) if (cell.matches(":?-{3,}:?")) return empty;
            String code = row[stockColumn];
            if (!batch.stocks().contains(code)) continue;
            var node = rows.addObject().put("stock_code",code);
            for (var col : metricColumns.entrySet()) {
                String value = row[col.getValue()];
                if ("roea".equals(col.getKey()) && value.endsWith("%"))
                    value = value.substring(0,value.length()-1).strip();
                if (value.length() <= 128 && value.matches("[+-]?\\d+(?:\\.\\d+)?"))
                    node.put(col.getKey(),new BigDecimal(value));
            }
        }
        return rows;
    }

    private static String[] cells(String line) {
        String value = line.strip();
        if (!value.startsWith("|") || !value.endsWith("|") || value.length() < 2
            || value.contains("\\|")) return new String[0];
        return java.util.Arrays.stream(value.substring(1,value.length()-1).split("\\|",-1))
            .map(String::strip).toArray(String[]::new);
    }

    private static boolean failed(JsonNode row) {
        return row.path("isError").asBoolean(false) || row.hasNonNull("error")
            || "error".equalsIgnoreCase(row.path("status").asText())
            || "failed".equalsIgnoreCase(row.path("status").asText());
    }
}
