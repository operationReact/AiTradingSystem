package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeAccountViewTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void fundsExposeOnlyKnownValues() throws Exception {
        var source = json.readTree("{\"cash\":\"1000.00\",\"marginused\":\"10\",\"actid\":\"private\",\"jKey\":\"secret\",\"unknown\":{\"cash\":\"999\"}}");
        var result = FlattradeAccountView.project(FlattradePiClient.AccountRead.FUNDS, source);
        assertEquals("1000.00", result.path("cash").asText());
        assertEquals("10", result.path("marginused").asText());
        assertEquals(2, result.size());
    }

    @Test void holdingsKeepExchangeMappingWithoutUnknownData() throws Exception {
        var source = json.readTree("[{\"holdqty\":\"3\",\"exch_tsym\":[{\"exch\":\"NSE\",\"tsym\":\"TEST-EQ\",\"private\":\"secret\"}],\"uid\":\"private\"}]");
        var result = FlattradeAccountView.project(FlattradePiClient.AccountRead.HOLDINGS, source).get(0);
        assertEquals("3", result.path("holdqty").asText());
        assertEquals("TEST-EQ", result.path("exch_tsym").get(0).path("tsym").asText());
        assertFalse(result.has("uid"));
        assertFalse(result.path("exch_tsym").get(0).has("private"));
    }

    @Test void invalidShapeDoesNotBecomeEmptyAccount() throws Exception {
        assertThrows(FlattradePiClient.ProviderFailure.class, () ->
            FlattradeAccountView.project(FlattradePiClient.AccountRead.POSITIONS, json.readTree("{}")));
        assertThrows(FlattradePiClient.ProviderFailure.class, () ->
            FlattradeAccountView.project(FlattradePiClient.AccountRead.HOLDINGS, json.readTree("[{}]")));
    }
}
