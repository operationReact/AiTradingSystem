package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeEtfDeliveryPayloadTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void buildsCashDeliveryLimitBuyOnly() {
        var payload = FlattradeEtfDeliveryPayload.build(json, "TEST01", "NSE",
            "TESTETF-EQ", 2, new BigDecimal("65.50"), "mint-test-001");
        assertEquals("C", payload.path("prd").asText());
        assertEquals("B", payload.path("trantype").asText());
        assertEquals("LMT", payload.path("prctyp").asText());
        assertEquals("DAY", payload.path("ret").asText());
        assertEquals("2", payload.path("qty").asText());
        assertEquals("65.5", payload.path("prc").asText());
        assertEquals("0", payload.path("dscqty").asText());
        assertEquals("mint-test-001", payload.path("remarks").asText());
        assertFalse(payload.has("jKey"));
    }

    @Test void rejectsDerivativesInvalidPricesAndQuantities() {
        assertThrows(IllegalArgumentException.class, () -> FlattradeEtfDeliveryPayload.build(json,
            "TEST01", "NFO", "TESTETF-EQ", 2, BigDecimal.ONE, "mint-test-001"));
        assertThrows(IllegalArgumentException.class, () -> FlattradeEtfDeliveryPayload.build(json,
            "TEST01", "NSE", "TESTETF-EQ", 0, BigDecimal.ONE, "mint-test-001"));
        assertThrows(IllegalArgumentException.class, () -> FlattradeEtfDeliveryPayload.build(json,
            "TEST01", "NSE", "TESTETF-EQ", 2, BigDecimal.ZERO, "mint-test-001"));
        assertThrows(IllegalArgumentException.class, () -> FlattradeEtfDeliveryPayload.build(json,
            "TEST01", "NSE", "TESTETF-EQ", 2, new BigDecimal("1.001"), "mint-test-001"));
    }
}
