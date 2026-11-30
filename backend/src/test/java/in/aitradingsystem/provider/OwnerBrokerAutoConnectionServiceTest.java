package in.aitradingsystem.provider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import in.aitradingsystem.config.AngelOneProperties;
import in.aitradingsystem.provider.angelone.*;
import in.aitradingsystem.provider.upstox.*;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;

class OwnerBrokerAutoConnectionServiceTest {
    private static final UUID OWNER = UUID.randomUUID();
    private static final String ISSUER = "https://issuer.example/pool";
    private static final String SUBJECT = "verified-owner";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T04:00:00Z"), ZoneOffset.UTC);
    private final CustomerIdentityStore identities = mock(CustomerIdentityStore.class);
    private final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    private final CustomerAngelOneSessionService angel = mock(CustomerAngelOneSessionService.class);
    private final OwnerAngelOneSsmService ssm = mock(OwnerAngelOneSsmService.class);
    private final OwnerAngelOneLambdaService lambda = mock(OwnerAngelOneLambdaService.class);
    private final CustomerAngelOneLiveQuoteService live = mock(CustomerAngelOneLiveQuoteService.class);
    private final AngelOneProperties props = mock(AngelOneProperties.class);
    private final CustomerUpstoxOAuthService upstox = mock(CustomerUpstoxOAuthService.class);
    private final OwnerUpstoxTotpService totp = mock(OwnerUpstoxTotpService.class);
    private static final String PAUSE_QUERY = "SELECT EXISTS (SELECT 1 FROM owner_broker_auto_restore_pause WHERE user_id=:id AND broker=:broker)";

    private OwnerBrokerAutoConnectionService service(boolean enabled) {
        return new OwnerBrokerAutoConnectionService(identities, jdbc, angel, ssm, lambda, live,
            props, upstox, totp, CLOCK, SUBJECT, ISSUER, enabled);
    }
    private void paused(String broker, boolean paused) {
        when(jdbc.sql(PAUSE_QUERY).param("id", OWNER).param("broker", broker).query(Boolean.class).single())
            .thenReturn(paused);
    }
    @BeforeEach
    void setup() {
        when(identities.find("cognito", ISSUER, SUBJECT)).thenReturn(Optional.of(
            new CustomerIdentityStore.CustomerAccount(OWNER, "ACTIVE", "CUSTOMER", "Owner", "owner@example.com")));
        var disconnected = new CustomerAngelOneSessionService.ConnectionStatus(false, "ANGEL_ONE", null, null, false);
        when(angel.status(OWNER)).thenReturn(disconnected);
        when(lambda.status(OWNER)).thenReturn(disconnected);
        when(upstox.status(OWNER)).thenReturn(new CustomerUpstoxOAuthService.Status(true, false, "UPSTOX", null, null, false));
        when(ssm.available()).thenReturn(true);
        when(totp.available()).thenReturn(true);
        when(ssm.connect(OWNER)).thenReturn(new CustomerAngelOneSessionService.ConnectionStatus(true, "ANGEL_ONE", "***123", CLOCK.instant().plusSeconds(3600), false));
        when(totp.connect(OWNER)).thenReturn(new CustomerUpstoxOAuthService.Status(true, true, "UPSTOX", "***123", CLOCK.instant().plusSeconds(3600), false));
        paused("ANGEL_ONE", false);
        paused("UPSTOX", false);
    }

    @Test
    void restoresBothWithoutAppSessionAndBoundsRepeatedAttempts() {
        var service = service(true);
        service.restore();
        service.restore();
        verify(ssm, times(1)).connect(OWNER);
        verify(totp, times(1)).connect(OWNER);
    }

    @Test
    void failureInOneBrokerDoesNotBlockTheOther() {
        when(ssm.connect(OWNER)).thenThrow(new IllegalStateException("provider unavailable"));
        service(true).restore();
        verify(totp).connect(OWNER);
    }

    @Test
    void disabledAndUnboundOwnerNeverConnect() {
        service(false).restore();
        when(identities.find("cognito", ISSUER, SUBJECT)).thenReturn(Optional.empty());
        service(true).restore();
        verify(ssm, never()).connect(any());
        verify(totp, never()).connect(any());
    }

    @Test
    void pausedBrokerRemainsPausedAndOtherBrokerRestores() {
        paused("ANGEL_ONE", true);
        var service = service(true);
        service.restore();
        verify(ssm, never()).connect(any());
        verify(totp).connect(OWNER);
        assertEquals(409, assertThrows(ResponseStatusException.class,
            () -> service.connectAngel(OWNER, false)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
            () -> service.connectAngel(UUID.randomUUID(), true)).getStatusCode().value());
    }

    @Test
    void validSessionsAreNotReauthenticated() {
        when(angel.status(OWNER)).thenReturn(new CustomerAngelOneSessionService.ConnectionStatus(true, "ANGEL_ONE", "***123", CLOCK.instant().plusSeconds(3600), false));
        when(upstox.status(OWNER)).thenReturn(new CustomerUpstoxOAuthService.Status(true, true, "UPSTOX", "***123", CLOCK.instant().plusSeconds(3600), false));
        service(true).restore();
        verify(ssm, never()).connect(any());
        verify(totp, never()).connect(any());
    }
}
