package in.aitradingsystem.provider.upstox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.match.MockRestRequestMatchers;

/** Exercises the real RestClient request and response path against the official Upstox endpoint shapes. */
class UpstoxMarginChargesContractTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final UpstoxApiClient api = new UpstoxApiClient(builder);
    private static final String KEY = "NSE_EQ|INE669E01016";

    @Test
    void orderMarginUsesPostWithOfficialBodyAndReadsRequiredMargin() {
        server.expect(requestTo("https://api.upstox.com/v2/charges/margin"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer session-token"))
            .andExpect(MockRestRequestMatchers.content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(MockRestRequestMatchers.content().string(containsString("\"instruments\"")))
            .andExpect(MockRestRequestMatchers.content().string(containsString("\"instrument_key\":\"" + KEY + "\"")))
            .andExpect(MockRestRequestMatchers.content().string(containsString("\"quantity\":10")))
            .andExpect(MockRestRequestMatchers.content().string(containsString("\"product\":\"I\"")))
            .andExpect(MockRestRequestMatchers.content().string(containsString("\"transaction_type\":\"BUY\"")))
            .andRespond(withSuccess("""
                {"status":"success","data":{"required_margin":2500.5,"final_margin":2500.5,
                  "margins":[{"equity_margin":2500.5,"total_margin":2500.5}]}}
                """, MediaType.APPLICATION_JSON));

        var data = api.orderMargin("session-token", new UpstoxApiClient.MarginInstrument(
            KEY, 10, "I", "BUY", new BigDecimal("250.05")));

        assertThat(data.path("required_margin").decimalValue()).isEqualByComparingTo("2500.5");
        assertThat(data.path("margins").get(0).path("equity_margin").decimalValue()).isEqualByComparingTo("2500.5");
        server.verify();
    }

    @Test
    void brokerageChargesUsesGetWithEncodedQueryAndReadsOfficialChargeFields() {
        server.expect(requestTo(startsWith("https://api.upstox.com/v2/charges/brokerage?")))
            .andExpect(method(HttpMethod.GET))
            .andExpect(requestTo(containsString("instrument_token=NSE_EQ%7CINE669E01016")))
            .andExpect(requestTo(containsString("quantity=10")))
            .andExpect(requestTo(containsString("product=I")))
            .andExpect(requestTo(containsString("transaction_type=SELL")))
            .andExpect(requestTo(containsString("price=250.05")))
            .andExpect(header("Authorization", "Bearer session-token"))
            .andRespond(withSuccess("""
                {"status":"success","data":{"charges":{"total":41.25,"brokerage":20.0,
                  "taxes":{"gst":3.6,"stt":2.5,"stamp_duty":0.03},
                  "other_charges":{"transaction":0.9,"clearing":0.0,"ipft":0.02,"sebi_turnover":0.01},
                  "dp_plan":{"name":"plan","min_expense":0.0}}}}
                """, MediaType.APPLICATION_JSON));

        var data = api.brokerageCharges("session-token", KEY, 10, "I", "SELL", new BigDecimal("250.05"));

        assertThat(data.path("charges").path("total").decimalValue()).isEqualByComparingTo("41.25");
        assertThat(data.path("charges").path("taxes").path("stt").decimalValue()).isEqualByComparingTo("2.5");
        server.verify();
    }

    @Test
    void providerValidationOnChargesIsMappedToAFixedCodeWithoutForwardingProviderText() {
        server.expect(requestTo(startsWith("https://api.upstox.com/v2/charges/brokerage?")))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"errors\":[{\"errorCode\":\"UDAPI1059\",\"message\":\"private detail\"}]}"));

        assertThatThrownBy(() -> api.brokerageCharges("session-token", KEY, 10, "I", "BUY", new BigDecimal("1")))
            .isInstanceOf(UpstoxApiClient.UpstoxProviderException.class)
            .hasMessage("UPSTOX_CHARGES_REQUEST_REJECTED")
            .hasMessageNotContaining("private detail");
        server.verify();
    }

    @Test
    void expiredSessionOnMarginIsReportedAsSessionExpired() {
        server.expect(requestTo("https://api.upstox.com/v2/charges/margin"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> api.orderMargin("session-token", new UpstoxApiClient.MarginInstrument(
                KEY, 10, "I", "BUY", new BigDecimal("1"))))
            .isInstanceOf(UpstoxApiClient.UpstoxProviderException.class)
            .hasMessage("UPSTOX_SESSION_EXPIRED");
        server.verify();
    }

    @Test
    void missingTokenIsRejectedBeforeAnyNetworkCall() {
        assertThatThrownBy(() -> api.brokerageCharges(" ", KEY, 10, "I", "BUY", new BigDecimal("1")))
            .isInstanceOf(UpstoxApiClient.UpstoxProviderException.class)
            .hasMessage("UPSTOX_NOT_CONNECTED");
        server.verify();
    }

    @Test
    void fundsMaintenanceStillMapsToItsOwnCodeAfterTheSharedHelperRefactor() {
        server.expect(requestTo("https://api.upstox.com/v2/user/get-funds-and-margin"))
            .andRespond(withStatus(HttpStatus.LOCKED));

        assertThatThrownBy(() -> api.funds("session-token"))
            .isInstanceOf(UpstoxApiClient.UpstoxProviderException.class)
            .hasMessage("UPSTOX_FUNDS_MAINTENANCE");
        server.verify();
    }
}
