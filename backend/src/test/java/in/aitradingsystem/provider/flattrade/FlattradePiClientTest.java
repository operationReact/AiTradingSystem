package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlattradePiClientTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void authorizationUsesOfficialHostAndEncodesKey() {
        var client = new FlattradePiClient(mapper, (url, body) -> { throw new AssertionError(); });
        assertEquals("https://auth.flattrade.in/?app_key=a%26b", client.authorizationUrl("a&b").toString());
    }

    @Test
    void exchangesCodeWithHashAndBindsExpectedAccount() throws Exception {
        var client = new FlattradePiClient(mapper, (url, body) -> {
            assertEquals("https://authapi.flattrade.in/trade/apitoken", url);
            var payload = mapper.readTree(body);
            assertEquals("a", payload.path("api_key").asText());
            assertEquals("b", payload.path("request_code").asText());
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", payload.path("api_secret").asText());
            return "{\"status\":\"Ok\",\"client\":\"FZ123\",\"token\":\"private-token\"}";
        });
        var session = client.exchange("a", "c", "b", "FZ123");
        assertEquals("FZ123", session.client());
        assertFalse(session.toString().contains("private-token"));
        var mismatch = assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> client.exchange("a", "c", "b", "FZ999"));
        assertEquals("FLATTRADE_AUTH_ACCOUNT_MISMATCH", mismatch.getMessage());
    }

    @Test
    void separatesProviderDenialAndMissingTokenWithoutReflectingProviderData() {
        var denied = new FlattradePiClient(mapper, (url, body) ->
            "{\"status\":\"Not_Ok\",\"emsg\":\"private-provider-message\"}");
        var missing = new FlattradePiClient(mapper, (url, body) ->
            "{\"status\":\"Ok\",\"client\":\"FZ123\",\"token\":\"\"}");
        assertEquals("FLATTRADE_AUTH_REJECTED",
            assertThrows(FlattradePiClient.ProviderFailure.class,
                () -> denied.exchange("a", "c", "b", "FZ123")).getMessage());
        assertEquals("FLATTRADE_AUTH_TOKEN_INVALID",
            assertThrows(FlattradePiClient.ProviderFailure.class,
                () -> missing.exchange("a", "c", "b", "FZ123")).getMessage());
    }

    @Test
    void readsDeliveryHoldingsUsingV2EndpointAndBody() {
        var client = new FlattradePiClient(mapper, (url, body) -> {
            assertEquals("https://piconnect.flattrade.in/PiConnectAPI/Holdings", url);
            assertEquals("jData={\"uid\":\"FZ123\",\"actid\":\"FZ123\",\"prd\":\"C\"}&jKey=token", body);
            return "[{\"stat\":\"Ok\",\"holdqty\":\"10\"}]";
        });
        assertEquals("10", client.read(new FlattradePiClient.Session("FZ123", "token"),
            FlattradePiClient.AccountRead.HOLDINGS).get(0).path("holdqty").asText());
    }

    @Test
    void rejectsProviderErrorsInsteadOfReportingEmptyBalance() {
        var client = new FlattradePiClient(mapper, (url, body) ->
            "{\"stat\":\"Not_Ok\",\"emsg\":\"Session Expired: token\"}");
        var error = assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> client.read(new FlattradePiClient.Session("FZ123", "token"), FlattradePiClient.AccountRead.FUNDS));
        assertEquals("FLATTRADE_READ_REJECTED", error.getMessage());
    }

    @Test
    void rejectsBodyInjectionBeforeTransport() {
        var client = new FlattradePiClient(mapper, (url, body) -> { throw new AssertionError(); });
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> client.read(new FlattradePiClient.Session("FZ123", "token&jKey=other"),
                FlattradePiClient.AccountRead.ORDERS));
    }
}
