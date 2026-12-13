package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;

/** Explicit account display allowlists. No account IDs, tokens, provider errors or arbitrary metadata. */
final class FlattradeAccountView {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Set<String> FUNDS = Set.of("cash","payin","payout","marginused","brkcollamt",
        "unclearedcash","daycash","turnover","pendordval","urmtom","grexpo","rpnl");
    private static final Set<String> HOLDINGS = Set.of("holdqty","dpqty","npoadqty","colqty","benqty",
        "unplgdqty","brkcolqty","btstqty","btstcolqty","usedqty","upldprc",
        "quantity","lp","holdingvalue","average_price");
    private static final Set<String> SYMBOL = Set.of("exch","tsym","token","pp","ti","ls");
    private static final Set<String> POSITIONS = Set.of("exch","tsym","token","prd","netqty","netavgprc",
        "daybuyqty","daysellqty","daybuyavgprc","daysellavgprc","lp","rpnl","urmtom","bep","instname");
    private static final Set<String> ORDERS = Set.of("exch","tsym","prd","norenordno","exchordid","status",
        "trantype","prctyp","qty","prc","avgprc","fillshares","trgprc","ret","norentm","exch_tm");
    private static final Set<String> TRADES = Set.of("exch","tsym","prd","norenordno","exchordid","trantype",
        "qty","prc","flid","flqty","flprc","fltm","fillshares","norentm","exch_tm");

    static JsonNode project(FlattradePiClient.AccountRead kind, JsonNode source) {
        if (kind == FlattradePiClient.AccountRead.FUNDS) return fields(source, FUNDS);
        if (source == null || !source.isArray()) throw invalid();
        var result = JSON.arrayNode();
        for (JsonNode row : source) {
            ObjectNode clean = fields(row, switch (kind) {
                case HOLDINGS -> HOLDINGS;
                case POSITIONS -> POSITIONS;
                case ORDERS -> ORDERS;
                case TRADES -> TRADES;
                default -> throw invalid();
            });
            if (kind == FlattradePiClient.AccountRead.HOLDINGS) {
                var symbols = row.get("exch_tsym");
                if (symbols == null || !symbols.isArray()) throw invalid();
                var safe = JSON.arrayNode();
                for (JsonNode symbol : symbols) safe.add(fields(symbol, SYMBOL));
                clean.set("exch_tsym", safe);
            }
            result.add(clean);
        }
        return result;
    }

    private static ObjectNode fields(JsonNode source, Set<String> allowed) {
        if (source == null || !source.isObject()) throw invalid();
        var clean = JSON.objectNode();
        for (String key : allowed) {
            JsonNode value = source.get(key);
            if (value != null && (value.isTextual() || value.isNumber())
                    && value.asText().length() <= 256) clean.set(key, value);
        }
        return clean;
    }

    private static FlattradePiClient.ProviderFailure invalid() {
        return new FlattradePiClient.ProviderFailure("FLATTRADE_INVALID_ACCOUNT_RESPONSE");
    }
}
