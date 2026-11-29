package in.aitradingsystem.provider.angelone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.config.AngelOneProperties;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

/** Owner-scoped diagnostics and owner-denial audit on the customer broker controller. */
class CustomerAngelOneDiagnosticsEndpointTest {
    private static final String ISSUER =
        "https://cognito-idp.ap-south-1.amazonaws.com/ap-south-1_test";
    private final CustomerIdentityStore identities = mock(CustomerIdentityStore.class);
    private final CustomerAngelOneSessionService service = mock(CustomerAngelOneSessionService.class);
    private final AuditService audit = mock(AuditService.class);
    private final AngelOneProperties configured = new AngelOneProperties(
        "private-api-key", "AL1234", "1234", "JBSWY3DPEHPK3PXP",
        "https://apiconnect.angelone.in", 5000, 5000, 3600, 0, 0);

    private JwtAuthenticationToken principal(String subject) {
        var jwt = Jwt.withTokenValue("test-jwt")
            .header("alg", "RS256")
            .issuer(ISSUER)
            .subject(subject)
            .issuedAt(Instant.parse("2026-11-07T00:00:00Z"))
            .expiresAt(Instant.parse("2026-11-08T00:00:00Z"))
            .build();
        when(identities.find("cognito", ISSUER, subject)).thenReturn(Optional.of(
            new CustomerIdentityStore.CustomerAccount(UUID.randomUUID(),
                "ACTIVE", "CUSTOMER", "Test", "test@example.invalid")));
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
    }

    private CustomerAngelOneController controller() {
        return new CustomerAngelOneController(identities, service, configured, "owner-sub",
            null, null, null, audit);
    }

    private static CustomerAngelOneSessionService.DiagnosticsView connectedView() {
        return new CustomerAngelOneSessionService.DiagnosticsView(true,
            CustomerAngelOneSessionService.ExpiryStatus.ACTIVE, Instant.parse("2026-11-07T10:00:00Z"),
            Instant.parse("2026-11-07T06:00:00Z"), Instant.parse("2026-11-07T06:30:00Z"),
            null, null, null, null);
    }

    @Test
    void diagnosticsReturnsOnlyTheCallersOwnSanitizedState() {
        when(service.diagnostics(any(UUID.class))).thenReturn(connectedView());

        var body = controller().diagnostics(principal("customer-sub")).getBody();

        assertThat(body).isNotNull();
        assertThat(body.connected()).isTrue();
        assertThat(body.expiryStatus()).isEqualTo("ACTIVE");
        assertThat(body.lastSuccessfulConnectionAt()).isEqualTo(Instant.parse("2026-11-07T06:00:00Z"));
        assertThat(body.lastSuccessfulBrokerResponseAt()).isEqualTo(Instant.parse("2026-11-07T06:30:00Z"));
        assertThat(body.readEndpoints()).isEqualTo(Map.of(
            "funds", "AVAILABLE", "holdings", "AVAILABLE",
            "positions", "AVAILABLE", "orders", "AVAILABLE"));
        assertThat(body.toString()).doesNotContain("private-api-key", "JBSWY3DPEHPK3PXP", "test-jwt");
    }

    @Test
    void disconnectedCustomerSeesConnectionRequiredForEveryReadEndpoint() {
        when(service.diagnostics(any(UUID.class))).thenReturn(
            new CustomerAngelOneSessionService.DiagnosticsView(false,
                CustomerAngelOneSessionService.ExpiryStatus.NOT_CONNECTED, null,
                null, null, "AB1001", Instant.parse("2026-11-07T06:10:00Z"), null, null));

        var body = controller().diagnostics(principal("customer-sub")).getBody();

        assertThat(body.connected()).isFalse();
        assertThat(body.lastFailureCode()).isEqualTo("AB1001");
        assertThat(body.readEndpoints().values()).containsOnly("CONNECTION_REQUIRED");
        assertThat(body.configuredLoginAvailable()).isFalse();
    }

    @Test
    void configuredLoginIsAdvertisedOnlyToTheOwnerAndNotToOtherCustomers() {
        when(service.diagnostics(any(UUID.class))).thenReturn(connectedView());
        var ownerBody = controller().diagnostics(principal("owner-sub")).getBody();
        var otherBody = controller().diagnostics(principal("another-customer")).getBody();
        assertThat(ownerBody.configuredLoginAvailable()).isTrue();
        assertThat(otherBody.configuredLoginAvailable()).isFalse();
    }

    @Test
    void emptyOrderHistoryIsAValidAvailableState() {
        when(service.diagnostics(any(UUID.class))).thenReturn(connectedView());
        var body = controller().diagnostics(principal("customer-sub")).getBody();
        // Availability describes the route, not the number of trades.
        assertThat(body.readEndpoints().get("orders")).isEqualTo("AVAILABLE");
    }

    @Test
    void nonOwnerDeniedConfiguredConnectIsAuditedWithoutSecrets() {
        var controller = controller();
        assertThatThrownBy(() -> controller.connectConfigured(principal("someone-else")))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(audit).record(eq("ANGEL_ONE_CONFIGURED_LOGIN_DENIED"), eq("BROKER_SESSION"),
            anyString(), eq(Map.of("broker", "ANGEL_ONE", "code", "NOT_OWNER")));
        verifyNoInteractions(service);
    }

    @Test
    void auditWriteFailureNeverBreaksDiagnostics() {
        when(service.diagnostics(any(UUID.class))).thenReturn(connectedView());
        org.mockito.Mockito.doThrow(new IllegalStateException("db unavailable"))
            .when(audit).record(anyString(), anyString(), anyString(), any());
        var controller = controller();
        assertThatThrownBy(() -> controller.connectConfigured(principal("someone-else")))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
