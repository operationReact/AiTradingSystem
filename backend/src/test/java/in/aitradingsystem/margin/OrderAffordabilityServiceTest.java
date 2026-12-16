package in.aitradingsystem.margin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService.AccountData;
import in.aitradingsystem.provider.upstox.UpstoxApiClient.UpstoxProviderException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderAffordabilityServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T04:00:00Z");
    private static final String KEY = "NSE_EQ|INE669E01016";
    private static final UUID CUSTOMER = UUID.randomUUID();

    private final CustomerUpstoxOAuthService upstox = mock(CustomerUpstoxOAuthService.class);
    private final OrderAffordabilityService service =
            new OrderAffordabilityService(upstox, Clock.fixed(NOW, ZoneOffset.UTC));

    private static final String CHARGES = """
            {"charges":{"total":120.5,"brokerage":20.0,
              "taxes":{"gst":3.6,"stt":10.0,"stamp_duty":0.3},
              "other_charges":{"transaction":5.0,"clearing":0.0,"ipft":0.1,"sebi_turnover":0.05},
              "dp_plan":{"name":"x","min_expense":0.0}}}
            """;

    @Test
    void affordableOrderReportsBrokerValuesAndTheEstimatedChargesWithoutInventingActuals() {
        stubFunds(100_000.0);
        stubMargin(25_000.0);
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.AFFORDABLE);
        assertThat(result.reasonCode()).isNull();
        assertThat(result.availableMargin()).isEqualByComparingTo("100000.0");
        assertThat(result.requiredMargin()).isEqualByComparingTo("25000.0");
        assertThat(result.shortfall()).isEqualByComparingTo("0");
        assertThat(result.maxAffordableQuantity()).isEqualTo(100);
        assertThat(result.chargesStatus()).isEqualTo(OrderAffordabilityService.ChargesStatus.ESTIMATED);
        assertThat(result.estimatedCharges().total()).isEqualByComparingTo("120.5");
        assertThat(result.estimatedCharges().gst()).isEqualByComparingTo("3.6");
        assertThat(result.estimatedCharges().stampDuty()).isEqualByComparingTo("0.3");
        assertThat(result.estimatedCharges().sebiTurnover()).isEqualByComparingTo("0.05");
        assertThat(result.actualChargesStatus()).isEqualTo(OrderAffordabilityService.ACTUAL_CHARGES_STATUS);
        assertThat(result.fetchedAt()).isEqualTo(NOW);
    }

    @Test
    void insufficientMarginReportsTheShortfallAndTheLotRoundedAffordableQuantity() {
        stubFunds(10_000.0);
        stubMargin(25_000.0);
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.INSUFFICIENT_MARGIN);
        assertThat(result.reasonCode()).isEqualTo("REQUIRED_MARGIN_EXCEEDS_AVAILABLE_MARGIN");
        assertThat(result.shortfall()).isEqualByComparingTo("15000.0");
        // floor(100 * 10000 / 25000) = 40, already a multiple of lot 10.
        assertThat(result.maxAffordableQuantity()).isEqualTo(40);
    }

    @Test
    void zeroAvailableMarginAffordsNothing() {
        stubFunds(0.0);
        stubMargin(25_000.0);
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(10, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.INSUFFICIENT_MARGIN);
        assertThat(result.maxAffordableQuantity()).isZero();
    }

    @Test
    void riskBudgetCapsQuantityBelowTheMarginLimitAndIsReportedAsRiskLimitExceeded() {
        stubFunds(100_000.0);
        stubMargin(25_000.0);
        stubCharges(CHARGES);

        // Stop 10 below price, budget 500 => 50 shares, lot 10 => 50.
        var result = service.assess(CUSTOMER, request(100, 10,
            new BigDecimal("490.00"), new BigDecimal("500")));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.RISK_LIMIT_EXCEEDED);
        assertThat(result.reasonCode()).isEqualTo("REQUESTED_QUANTITY_EXCEEDS_RISK_BUDGET");
        assertThat(result.maxAffordableQuantity()).isEqualTo(50);
    }

    @Test
    void unavailableFundsIsReportedAsUnavailableNeverAsZeroCash() {
        when(upstox.funds(CUSTOMER)).thenThrow(new UpstoxProviderException("UPSTOX_FUNDS_MAINTENANCE"));
        stubMargin(25_000.0);
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.FUNDS_UNAVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("UPSTOX_FUNDS_MAINTENANCE");
        assertThat(result.availableMargin()).isNull();
        assertThat(result.shortfall()).isNull();
        assertThat(result.maxAffordableQuantity()).isNull();
        // The independent required-margin read is still reported.
        assertThat(result.requiredMargin()).isEqualByComparingTo("25000.0");
    }

    @Test
    void unavailableMarginIsReportedAsUnavailableNeverAsZeroRequirement() {
        stubFunds(100_000.0);
        when(upstox.orderMargin(any(), any())).thenThrow(new UpstoxProviderException("UPSTOX_READ_UNAVAILABLE"));
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.MARGIN_UNAVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("UPSTOX_READ_UNAVAILABLE");
        assertThat(result.requiredMargin()).isNull();
        assertThat(result.maxAffordableQuantity()).isNull();
    }

    @Test
    void missingRequiredMarginFieldIsUnavailableRatherThanZero() {
        stubFunds(100_000.0);
        stubMarginData("{\"final_margin\":0.0}");
        stubCharges(CHARGES);

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.MARGIN_UNAVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("UPSTOX_MARGIN_FIELD_MISSING");
    }

    @Test
    void unavailableChargesDoNotBlockTheAffordabilityDecision() {
        stubFunds(100_000.0);
        stubMargin(25_000.0);
        when(upstox.brokerageCharges(any(), anyString(), anyInt(), anyString(), anyString(), any()))
            .thenThrow(new UpstoxProviderException("UPSTOX_READ_UNAVAILABLE"));

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.AFFORDABLE);
        assertThat(result.chargesStatus()).isEqualTo(OrderAffordabilityService.ChargesStatus.UNAVAILABLE);
        assertThat(result.chargesReasonCode()).isEqualTo("UPSTOX_READ_UNAVAILABLE");
        assertThat(result.estimatedCharges()).isNull();
    }

    @Test
    void chargesWithoutTotalAreUnavailableNotZero() {
        stubFunds(100_000.0);
        stubMargin(25_000.0);
        stubCharges("{\"charges\":{\"brokerage\":20.0}}");

        var result = service.assess(CUSTOMER, request(100, 10, null, null));

        assertThat(result.chargesStatus()).isEqualTo(OrderAffordabilityService.ChargesStatus.UNAVAILABLE);
        assertThat(result.chargesReasonCode()).isEqualTo("UPSTOX_CHARGES_FIELD_MISSING");
        assertThat(result.estimatedCharges()).isNull();
    }

    @Test
    void angelOneIsUnsupportedAndNoBrokerIsCalled() {
        var result = service.assess(CUSTOMER, new OrderAffordabilityService.Request(
            OrderAffordabilityService.Broker.ANGEL_ONE, KEY, 100, 10, "I", "BUY",
            new BigDecimal("500"), null, null));

        assertThat(result.status()).isEqualTo(OrderAffordabilityService.Status.BROKER_UNSUPPORTED);
        assertThat(result.reasonCode()).isEqualTo(OrderAffordabilityService.ANGEL_ONE_REASON);
        assertThat(result.availableMargin()).isNull();
        assertThat(result.requiredMargin()).isNull();
        assertThat(result.estimatedCharges()).isNull();
        assertThat(result.chargesStatus()).isEqualTo(OrderAffordabilityService.ChargesStatus.BROKER_UNSUPPORTED);
        verifyNoInteractions(upstox);
    }

    @Test
    void staleOrWrongProviderEvidenceCannotApproveMargin() {
        when(upstox.funds(CUSTOMER)).thenReturn(new AccountData("UPSTOX",NOW.minusSeconds(31),
                json("{\"equity\":{\"available_margin\":100000}}")));
        stubMargin(25000);
        stubCharges(CHARGES);
        var stale=service.assess(CUSTOMER,request(100,10,null,null));
        assertThat(stale.status()).isEqualTo(OrderAffordabilityService.Status.FUNDS_UNAVAILABLE);
        assertThat(stale.availableMargin()).isNull();
        stubFunds(100000);
        when(upstox.orderMargin(any(),any())).thenReturn(new AccountData("ANGEL_ONE",NOW,
                json("{\"required_margin\":25000}")));
        assertThat(service.assess(CUSTOMER,request(100,10,null,null)).status())
                .isEqualTo(OrderAffordabilityService.Status.MARGIN_UNAVAILABLE);
        stubMargin(0);
        assertThat(service.assess(CUSTOMER,request(100,10,null,null)).reasonCode())
                .isEqualTo("UPSTOX_MARGIN_NONPOSITIVE");
    }

    @Test
    void invalidRequestsAreRejectedBeforeAnyBrokerCall() {
        assertInvalid(request(105, 10, null, null), "multiple of lotSize");
        assertInvalid(new OrderAffordabilityService.Request(OrderAffordabilityService.Broker.UPSTOX, "bad key",
            10, 10, "I", "BUY", new BigDecimal("500"), null, null), "instrumentKey");
        assertInvalid(new OrderAffordabilityService.Request(OrderAffordabilityService.Broker.UPSTOX, KEY,
            10, 10, "D", "BUY", new BigDecimal("500"), null, null), "intraday product I");
        assertInvalid(new OrderAffordabilityService.Request(OrderAffordabilityService.Broker.UPSTOX, KEY,
            10, 10, "I", "HOLD", new BigDecimal("500"), null, null), "BUY or SELL");
        assertInvalid(new OrderAffordabilityService.Request(OrderAffordabilityService.Broker.UPSTOX, KEY,
            10, 10, "I", "BUY", new BigDecimal("500"), new BigDecimal("490"), null), "supplied together");
        verifyNoInteractions(upstox);
    }

    private void assertInvalid(OrderAffordabilityService.Request request, String messageFragment) {
        assertThatThrownBy(() -> service.assess(CUSTOMER, request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(messageFragment);
    }

    private OrderAffordabilityService.Request request(int quantity, int lot, BigDecimal stop, BigDecimal risk) {
        return new OrderAffordabilityService.Request(OrderAffordabilityService.Broker.UPSTOX, KEY, quantity, lot,
            "I", "BUY", new BigDecimal("500.00"), stop, risk);
    }

    private void stubFunds(double available) {
        when(upstox.funds(CUSTOMER)).thenReturn(new AccountData("UPSTOX", NOW, json(
            "{\"equity\":{\"available_margin\":" + available + "}}")));
    }

    private void stubMargin(double required) {
        stubMarginData("{\"required_margin\":" + required + ",\"final_margin\":" + required + "}");
    }

    private void stubMarginData(String data) {
        when(upstox.orderMargin(any(), any())).thenReturn(new AccountData("UPSTOX", NOW, json(data)));
    }

    private void stubCharges(String data) {
        when(upstox.brokerageCharges(any(), anyString(), anyInt(), anyString(), anyString(), any()))
            .thenReturn(new AccountData("UPSTOX", NOW, json(data)));
    }

    private static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
