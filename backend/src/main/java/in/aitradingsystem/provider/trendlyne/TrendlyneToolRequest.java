package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.List;

/** Typed, read-only MCP tool arguments from the public Trendlyne reference.
 * Parameter tokens must be resolved by search_financial_parameters, not guessed.
 */
public final class TrendlyneToolRequest {
    public enum Tool {
        SEARCH_ENTITIES("search_entities"),
        SEARCH_PARAMETERS("search_financial_parameters"),
        STOCK_VALUES("get_stock_parameter_values");
        final String wireName;
        Tool(String name) { wireName = name; }
    }
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Tool tool;
    private final ObjectNode args;
    private TrendlyneToolRequest(Tool tool, ObjectNode args) { this.tool = tool; this.args = args.deepCopy(); }
    public String name() { return tool.wireName; }
    public ObjectNode arguments() { return args.deepCopy(); }
    public static TrendlyneToolRequest searchEntities(String query) {
        return new TrendlyneToolRequest(Tool.SEARCH_ENTITIES,
            JSON.createObjectNode().put("query", text(query)).put("entity_type","stock").put("limit",10));
    }
    public static TrendlyneToolRequest searchParameters(String query) {
        return new TrendlyneToolRequest(Tool.SEARCH_PARAMETERS, JSON.createObjectNode().put("query",text(query)));
    }
    public static TrendlyneToolRequest stockValues(List<String> codes, List<String> tokens) {
        var args = JSON.createObjectNode();
        var stocks = args.putArray("stock_codes");
        for (String code : identifiers(codes, TrendlyneRequestPlanner.STOCKS_PER_CALL)) stocks.add(code);
        var parameters = args.putArray("parameters");
        for (String token : identifiers(tokens, TrendlyneRequestPlanner.PARAMETERS_PER_CALL)) parameters.add(token);
        return new TrendlyneToolRequest(Tool.STOCK_VALUES,args);
    }
    private static String text(String value) {
        if (value == null || value.isBlank() || value.length() > 256)
            throw new IllegalArgumentException("Invalid research query");
        return value.strip();
    }
    private static List<String> identifiers(List<String> values, int max) {
        if (values == null || values.isEmpty() || values.size()>max)
            throw new IllegalArgumentException("Invalid batch size");
        var result = new LinkedHashSet<String>();
        for (String value : values) {
            if (value == null || !value.matches("[A-Za-z0-9_.&-]{1,128}"))
                throw new IllegalArgumentException("Invalid identifier");
            result.add(value);
        }
        return List.copyOf(result);
    }
}
