package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses the live {@code get_stock_parameter_values} compact text format (captured
 * 2026-12-18) and the {@code brokerSummaryData}/{@code buySellData} overview sections.
 *
 * <pre>
 * 630|Infosys|INFY|500209|2026-12-18      &lt;- trendlyne id|name|NSE code|BSE code|provider as-of
 *
 * Durability Score
 * INFY:70.00
 *
 * ---
 * </pre>
 *
 * Labels map to tokens only through the verified table below. An unknown label is
 * skipped (reported), never guessed. A code echoed that was not requested fails the
 * whole response. No network, persistence or trade decisions.
 */
public final class TrendlyneStockMetrics {
    private TrendlyneStockMetrics() {}

    /** Verified research tokens requested on every batch (≤50 per call). */
    public static final List<String> TOKENS = List.of(
        "tldurabilitymetric", "tlvaluationmetric", "absscore", "normscore", "pitroskif",
        "pettm", "roea", "roeaave3", "debtcea", "rsi", "sma50", "sma200", "macdsignal",
        "yearchangep", "pricepeavg5y", "priceupcurpevspeavg5yp", "insiderbuymonthplustoday",
        "mcapq", "rev3a", "rev5a", "ni3a", "rev1a");

    /** Exact provider labels observed in real responses for the tokens above. */
    static final Map<String, String> LABELS = Map.ofEntries(
        Map.entry("Durability Score", "tldurabilitymetric"),
        Map.entry("Valuation Score", "tlvaluationmetric"),
        Map.entry("Momentum Score", "absscore"),
        Map.entry("Norm. Momentum Score", "normscore"),
        Map.entry("Piotroski Score", "pitroskif"),
        Map.entry("PE TTM", "pettm"),
        Map.entry("ROE Ann. %", "roea"),
        Map.entry("ROE Ann. 3Y Avg %", "roeaave3"),
        Map.entry("Total Debt to Total Equity Ann.", "debtcea"),
        Map.entry("Day RSI", "rsi"),
        Map.entry("Day SMA50", "sma50"),
        Map.entry("Day SMA200", "sma200"),
        Map.entry("Day MACD Signal Line", "macdsignal"),
        Map.entry("1Yr Chg %", "yearchangep"),
        Map.entry("Fair Price 5YrPE", "pricepeavg5y"),
        Map.entry("Fair Price 5YrPE Upside%", "priceupcurpevspeavg5yp"),
        Map.entry("Insider & SAST Buys Last Month", "insiderbuymonthplustoday"),
        Map.entry("Market Cap", "mcapq"),
        Map.entry("Rev. Ann. 3Y Growth %", "rev3a"),
        Map.entry("Rev. Ann. 5Y Growth %", "rev5a"),
        Map.entry("Net Profit 3Y Growth %", "ni3a"),
        Map.entry("Revenue Growth Annual YoY %", "rev1a"));

    public record Metric(String stockCode, String metric, BigDecimal value, LocalDate providerAsOf) {}
    public enum Status { OK, UNRESOLVED_CODES, PLAN_RESTRICTED, PROVIDER_ERROR, UNPARSEABLE }
    public record Batch(Status status, List<Metric> metrics, List<String> unresolvedCodes,
                        List<String> skippedLabels) {}

    private static final Pattern UNRESOLVED =
        Pattern.compile("Could not resolve stock code\\(s\\):\\s*([A-Za-z0-9_.&,\\- ]+?)\\.?\\s*\\[code:1012]");
    private static final Pattern CODE = Pattern.compile("\\[code:(\\d{3,5})]");

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    /**
     * Unwraps an MCP tools/call result to the provider payload, keeping provider
     * error bodies (status/message) visible so codes 1012/1013 can be classified.
     * Returns null for an MCP-level error or an unrecognized envelope.
     */
    public static JsonNode providerPayload(JsonNode envelope) {
        if (envelope == null || envelope.path("isError").asBoolean(false)) return null;
        String text = null;
        var structured = envelope.path("structuredContent");
        if (structured.isObject() && structured.path("result").isTextual()) text = structured.path("result").asText();
        if (text == null)
            for (var item : envelope.path("content"))
                if ("text".equals(item.path("type").asText()) && item.path("text").isTextual()) {
                    text = item.path("text").asText();
                    break;
                }
        if (text == null || text.length() > 2_000_000) return null;
        String t = text.strip();
        if (t.startsWith("{")) {
            try { return JSON.readTree(t); } catch (Exception e) { return null; }
        }
        return JSON.getNodeFactory().textNode(text);
    }

    /** @param payload the text/JSON payload already unwrapped from the MCP envelope */
    public static Batch parse(JsonNode payload, List<String> requested) {
        if (payload == null || requested == null || requested.isEmpty()) return failed(Status.UNPARSEABLE);
        if (payload.isObject() && !"success".equals(payload.path("status").asText())) {
            String message = payload.path("message").asText("");
            var m = UNRESOLVED.matcher(message);
            if (m.find()) {
                var codes = new ArrayList<String>();
                for (String c : m.group(1).split(",")) {
                    String code = c.strip();
                    if (requested.contains(code)) codes.add(code);
                }
                return codes.isEmpty() ? failed(Status.PROVIDER_ERROR)
                    : new Batch(Status.UNRESOLVED_CODES, List.of(), List.copyOf(codes), List.of());
            }
            var code = CODE.matcher(message);
            if (code.find() && "1013".equals(code.group(1))) return failed(Status.PLAN_RESTRICTED);
            return failed(Status.PROVIDER_ERROR);
        }
        String text = payload.isObject() ? payload.path("data").asText(null) : payload.isTextual() ? payload.asText() : null;
        if (text == null || text.isBlank() || text.length() > 2_000_000) return failed(Status.UNPARSEABLE);
        return parseText(text, requested);
    }

    static Batch parseText(String text, List<String> requested) {
        String[] lines = text.strip().split("\\R", -1);
        var asOf = new LinkedHashMap<String, LocalDate>();
        int i = 0;
        while (i < lines.length && !lines[i].isBlank()) {
            String[] f = lines[i++].split("\\|", -1);
            if (f.length != 5 || !f[0].matches("\\d+") || !f[2].matches("[A-Za-z0-9_.&-]{1,64}"))
                return failed(Status.UNPARSEABLE);
            if (!requested.contains(f[2]) || asOf.containsKey(f[2])) return failed(Status.UNPARSEABLE);
            try { asOf.put(f[2], LocalDate.parse(f[4].strip())); }
            catch (RuntimeException e) { return failed(Status.UNPARSEABLE); }
        }
        if (asOf.isEmpty()) return failed(Status.UNPARSEABLE);
        var metrics = new ArrayList<Metric>();
        var skipped = new LinkedHashSet<String>();
        var seen = new java.util.HashSet<String>();
        while (i < lines.length) {
            while (i < lines.length && lines[i].isBlank()) i++;
            if (i >= lines.length) break;
            String label = lines[i++].strip();
            String token = LABELS.get(label);
            if (token != null && !seen.add(token)) return failed(Status.UNPARSEABLE);
            while (i < lines.length) {
                String line = lines[i++].strip();
                if (line.equals("---")) break;
                if (line.isEmpty()) continue;
                int colon = line.lastIndexOf(':');
                if (colon <= 0) return failed(Status.UNPARSEABLE);
                String code = line.substring(0, colon).strip();
                String raw = line.substring(colon + 1).strip();
                if (!asOf.containsKey(code)) return failed(Status.UNPARSEABLE);
                if (token == null) { skipped.add(label); continue; }
                if (raw.isEmpty() || raw.equalsIgnoreCase("None") || raw.equalsIgnoreCase("null")
                        || raw.equals("-") || raw.equalsIgnoreCase("NA")) continue;
                try {
                    var value = new BigDecimal(raw);
                    if (value.abs().compareTo(new BigDecimal("1e15")) > 0) continue;
                    metrics.add(new Metric(code, token, value, asOf.get(code)));
                } catch (NumberFormatException e) { /* non-numeric cell is missing data, not zero */ }
            }
        }
        return new Batch(Status.OK, List.copyOf(metrics), List.of(), List.copyOf(skipped));
    }

    private static Batch failed(Status status) {
        return new Batch(status, List.of(), List.of(), List.of());
    }

    public record Broker(BigDecimal avgTarget, BigDecimal avgUpsidePercent, BigDecimal aggRating,
                         Integer covering, Integer buy1y, Integer hold1y, Integer sell1y,
                         OffsetDateTime providerUpdatedAt, String buySellZone) {}

    private static final Set<String> ZONES = Set.of("Strong Buy Zone", "Buy Zone", "Neutral Zone",
        "Sell Zone", "Strong Sell Zone", "Hold Zone");

    /** brokerSummaryData / buySellData from the OVERVIEW text payload; null when absent. */
    public static Broker broker(String overviewText) {
        if (overviewText == null || overviewText.length() > 2_000_000) return null;
        var values = new LinkedHashMap<String, String>();
        String section = null;
        for (String line : overviewText.split("\\R")) {
            if (!line.startsWith(" ") && line.matches("[A-Za-z][A-Za-z0-9_]*:.*")) {
                section = line.substring(0, line.indexOf(':'));
                continue;
            }
            if (("brokerSummaryData".equals(section) || "buySellData".equals(section)) && line.startsWith("  ")
                    && !line.startsWith("   ")) {
                String s = line.strip();
                int colon = s.indexOf(':');
                if (colon > 0) values.put(section + "." + s.substring(0, colon), s.substring(colon + 1).strip());
            }
        }
        if (values.keySet().stream().noneMatch(k -> k.startsWith("brokerSummaryData."))) return null;
        OffsetDateTime updated = null;
        try {
            String u = values.get("brokerSummaryData.broker_last_update");
            if (u != null && !u.isBlank() && !"None".equals(u)) {
                try { updated = OffsetDateTime.parse(u); }
                catch (RuntimeException noOffset) {
                    // Provider sends IST wall time without an offset in some responses.
                    updated = java.time.LocalDateTime.parse(u).atZone(java.time.ZoneId.of("Asia/Kolkata")).toOffsetDateTime();
                }
            }
        } catch (RuntimeException ignored) { /* left unknown, shown as missing */ }
        String zone = values.get("buySellData.insight");
        if (zone != null && !ZONES.contains(zone)) zone = null;
        return new Broker(num(values.get("brokerSummaryData.broker_avg_target")),
            num(values.get("brokerSummaryData.broker_average_upside")),
            num(values.get("brokerSummaryData.broker_agg_rating")),
            integer(values.get("brokerSummaryData.broker_covered")),
            integer(values.get("brokerSummaryData.broker_buy_1Y")),
            integer(values.get("brokerSummaryData.broker_hold_1Y")),
            integer(values.get("brokerSummaryData.broker_sell_1Y")),
            updated, zone);
    }

    private static BigDecimal num(String v) {
        if (v == null || v.isBlank() || "None".equals(v)) return null;
        try { return new BigDecimal(v); } catch (NumberFormatException e) { return null; }
    }

    private static Integer integer(String v) {
        var n = num(v);
        if (n == null) return null;
        try { return n.intValueExact(); } catch (ArithmeticException e) { return null; }
    }
}
