package in.aitradingsystem.provider.angelone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.audit.AuditService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Sanitized diagnostics and audit recording for the customer's own Angel One session.
 * Verifies that failure codes are recorded without the provider message, PIN, TOTP,
 * API key or token, and that a customer sees only their own state.
 */
class CustomerAngelOneDiagnosticsAuditTest {
    private static final String KEY = "private-api-key-value";
    private static final String JWT = "jwt-secret-token-value";
    private final AngelOneApiClient api = mock(AngelOneApiClient.class);
    private final AngelOneRateLimiter limiter = mock(AngelOneRateLimiter.class);
    private final AuditService audit = mock(AuditService.class);
    private final ObjectMapper mapper = new ObjectMapper();

    /** Mutable clock so expiry can be exercised deterministically. */
    static final class MutableClock extends Clock {
        Instant now;
        MutableClock(Instant start) { this.now = start; }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-07T06:00:00Z"));

    private CustomerAngelOneSessionService service() {
        return new CustomerAngelOneSessionService(api, limiter, clock, audit);
    }

    private void stubLogin() throws Exception {
        when(api.customerLogin(eq(KEY), eq("AL1234"), eq("1234"), anyString()))
            .thenReturn(new AngelOneApiClient.LoginTokens(JWT, "refresh", "feed"));
        when(api.customerProfile(eq(KEY), eq(JWT)))
            .thenReturn(mapper.readTree("{\"clientcode\":\"AL1234\"}"));
    }

    private Map<String, Object> lastAuditDetails(String eventType) {
        ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(eventType), eq("BROKER_SESSION"), anyString(), details.capture());
        return details.getValue();
    }

    @Test
    void successfulConnectRecordsTimestampAndAuditsWithoutSecrets() throws Exception {
        stubLogin();
        var service = service();
        service.connect(UUID.randomUUID(), KEY, "AL1234", "1234", "123456");

        var details = lastAuditDetails("ANGEL_ONE_CONNECTED");
        assertThat(details).containsEntry("broker", "ANGEL_ONE").containsEntry("code", "OK");
        assertThat(details.toString()).doesNotContain(KEY, JWT, "1234", "123456");
    }

    @Test
    void failedConnectRecordsOnlySanitizedCodeAndNoProviderMessage() throws Exception {
        when(api.customerLogin(eq(KEY), eq("AL1234"), eq("1234"), anyString()))
            .thenThrow(new AngelOneException(AngelOneException.Kind.REJECTED, "AB1001",
                "Invalid PIN 1234 for key " + KEY));
        UUID user = UUID.randomUUID();
        var service = service();

        assertThatThrownBy(() -> service.connect(user, KEY, "AL1234", "1234", "123456"))
            .isInstanceOf(AngelOneException.class);

        var details = lastAuditDetails("ANGEL_ONE_CONNECT_FAILED");
        assertThat(details).containsEntry("code", "AB1001");
        assertThat(details.toString()).doesNotContain(KEY, "1234", "Invalid PIN");
        var diagnostics = service.diagnostics(user);
        assertThat(diagnostics.connected()).isFalse();
        assertThat(diagnostics.lastFailureCode()).isEqualTo("AB1001");
        assertThat(diagnostics.lastSuccessfulConnectionAt()).isNull();
    }

    @Test
    void expiredSessionIsReportedAndAudited() throws Exception {
        stubLogin();
        UUID user = UUID.randomUUID();
        var service = service();
        service.connect(user, KEY, "AL1234", "1234", "123456");
        assertThat(service.diagnostics(user).expiryStatus())
            .isEqualTo(CustomerAngelOneSessionService.ExpiryStatus.ACTIVE);

        clock.now = clock.now.plus(Duration.ofHours(4));

        var view = service.diagnostics(user);
        assertThat(view.connected()).isFalse();
        assertThat(view.expiryStatus()).isEqualTo(CustomerAngelOneSessionService.ExpiryStatus.EXPIRED);
        assertThat(view.lastEndReason()).isEqualTo("EXPIRED");
        assertThat(lastAuditDetails("ANGEL_ONE_SESSION_EXPIRED")).containsEntry("code", "EXPIRED");
    }

    @Test
    void disconnectIsAudited() throws Exception {
        stubLogin();
        UUID user = UUID.randomUUID();
        var service = service();
        service.connect(user, KEY, "AL1234", "1234", "123456");

        service.disconnect(user);

        assertThat(service.diagnostics(user).lastEndReason()).isEqualTo("DISCONNECTED");
        lastAuditDetails("ANGEL_ONE_SESSION_DISCONNECTED");
    }

    @Test
    void providerAuthFailureOnReadIsAuditedAndEndsTheSession() throws Exception {
        stubLogin();
        UUID user = UUID.randomUUID();
        var service = service();
        service.connect(user, KEY, "AL1234", "1234", "123456");
        when(api.customerFunds(eq(KEY), eq(JWT)))
            .thenThrow(new AngelOneException(AngelOneException.Kind.SESSION_EXPIRED, "AG8001",
                "Invalid token"));

        assertThatThrownBy(() -> service.funds(user)).isInstanceOf(AngelOneException.class);

        assertThat(lastAuditDetails("ANGEL_ONE_API_AUTH_FAILED")).containsEntry("code", "AG8001");
        var view = service.diagnostics(user);
        assertThat(view.connected()).isFalse();
        assertThat(view.lastFailureCode()).isEqualTo("AG8001");
    }

    @Test
    void successfulBrokerResponseIsTimestampedAndEmptyCollectionsAreValid() throws Exception {
        stubLogin();
        UUID user = UUID.randomUUID();
        var service = service();
        service.connect(user, KEY, "AL1234", "1234", "123456");
        when(api.customerHoldings(eq(KEY), eq(JWT))).thenReturn(mapper.readTree("{\"holdings\":[]}"));
        when(api.customerPositions(eq(KEY), eq(JWT))).thenReturn(mapper.readTree("[]"));
        when(api.customerOrders(eq(KEY), eq(JWT))).thenReturn(mapper.readTree("[]"));

        var holdings = service.holdings(user);
        var positions = service.positions(user);
        var orders = service.orders(user);

        assertThat(holdings.data().get("holdings").isEmpty()).isTrue();
        assertThat(positions.data().isEmpty()).isTrue();
        assertThat(orders.data().isEmpty()).isTrue();
        var view = service.diagnostics(user);
        assertThat(view.lastSuccessfulBrokerResponseAt()).isEqualTo(clock.now);
        assertThat(view.lastFailureCode()).isNull();
    }

    @Test
    void diagnosticsAreScopedToTheCallingCustomerOnly() throws Exception {
        stubLogin();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        var service = service();
        service.connect(alice, KEY, "AL1234", "1234", "123456");

        var bobView = service.diagnostics(bob);

        assertThat(bobView.connected()).isFalse();
        assertThat(bobView.lastSuccessfulConnectionAt()).isNull();
        assertThat(bobView.expiryStatus())
            .isEqualTo(CustomerAngelOneSessionService.ExpiryStatus.NOT_CONNECTED);
        assertThat(service.diagnostics(alice).connected()).isTrue();
    }

    @Test
    void auditFailureNeverBreaksTheBrokerFlow() throws Exception {
        stubLogin();
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
            .when(audit).record(anyString(), anyString(), anyString(), any());
        var service = service();

        var status = service.connect(UUID.randomUUID(), KEY, "AL1234", "1234", "123456");

        assertThat(status.connected()).isTrue();
    }
}
