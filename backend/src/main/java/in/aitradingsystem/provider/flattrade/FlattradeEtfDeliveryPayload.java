package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;

/**
 * Pi V2 cash-delivery limit BUY payload contract. An instrument must already
 * be resolved and classified as an ETF by the trusted instrument master.
 * This class neither authorizes nor sends an order.
 */
final class FlattradeEtfDeliveryPayload {
    private FlattradeEtfDeliveryPayload() {}

    static ObjectNode build(ObjectMapper json, String client, String exchange,
            String tradingSymbol, int quantity, BigDecimal limitPrice, String orderReference) {
        if (client == null || !client.matches("[A-Za-z0-9_-]{1,128}")
                || !("NSE".equals(exchange) || "BSE".equals(exchange))
                || tradingSymbol == null || !tradingSymbol.matches("[A-Za-z0-9._-]{1,64}")
                || quantity < 1 || quantity > 10000
                || limitPrice == null || limitPrice.signum() <= 0
                || limitPrice.compareTo(new BigDecimal("1000000")) > 0
                || limitPrice.stripTrailingZeros().scale() > 2
                || orderReference == null || !orderReference.matches("[A-Za-z0-9_-]{8,32}"))
            throw new IllegalArgumentException("FLATTRADE_INVALID_ETF_ORDER");
        return json.createObjectNode()
            .put("uid", client).put("actid", client)
            .put("exch", exchange).put("tsym", tradingSymbol)
            .put("qty", Integer.toString(quantity))
            .put("prc", limitPrice.stripTrailingZeros().toPlainString())
            .put("dscqty", "0").put("prd", "C").put("trantype", "B")
            .put("prctyp", "LMT").put("ret", "DAY")
            .put("remarks", orderReference).put("ordersource", "API");
    }
}
