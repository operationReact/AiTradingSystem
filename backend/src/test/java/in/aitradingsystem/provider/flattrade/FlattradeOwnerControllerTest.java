package in.aitradingsystem.provider.flattrade;

import in.aitradingsystem.user.CustomerIdentityStore;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlattradeOwnerControllerTest {
    private final FlattradeOwnerSession session = mock(FlattradeOwnerSession.class);
    private final CustomerIdentityStore identities = mock(CustomerIdentityStore.class);
    private final FlattradeOwnerController controller = new FlattradeOwnerController(session, identities, "owner");

    @Test void unauthenticatedAccountRoutesRejectBeforeSessionAccess() {
        assertThrows(ResponseStatusException.class, () -> controller.status(null));
        assertThrows(ResponseStatusException.class, () -> controller.start(null));
        assertThrows(ResponseStatusException.class, () -> controller.disconnect(null));
        verifyNoInteractions(session, identities);
    }

    @Test void browserLaunchSetsRestrictedCookieAndRedirects() {
        when(session.openBrowser("ticket")).thenReturn(new FlattradeOwnerSession.BrowserLaunch(
            URI.create("https://auth.flattrade.in/?app_key=test"), "synthetic-cookie"));
        var result = controller.launch("ticket");
        assertEquals(HttpStatus.SEE_OTHER, result.getStatusCode());
        String cookie = result.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(cookie);
        assertTrue(cookie.contains("HttpOnly"));
        assertTrue(cookie.contains("Secure"));
        assertTrue(cookie.contains("SameSite=Lax"));
        assertTrue(cookie.contains("Path=/api/customer/brokers/flattrade/callback"));
        assertEquals("no-referrer", result.getHeaders().getFirst("Referrer-Policy"));
    }

    @Test void callbackConsumesCodeAndClearsCookieWithoutEchoingSecrets() {
        var result = controller.callback("synthetic-cookie", "synthetic-code");
        verify(session).complete("synthetic-cookie", "synthetic-code");
        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertFalse(result.getBody().contains("synthetic"));
        assertTrue(result.getHeaders().getFirst(HttpHeaders.SET_COOKIE).contains("Max-Age=0"));
    }

    @Test void diagnosticCategoriesAreStrictlyAllowlisted() {
        assertEquals("FLATTRADE_AUTH_ACCOUNT_MISMATCH",
            FlattradeOwnerController.callbackFailureCode("FLATTRADE_AUTH_ACCOUNT_MISMATCH"));
        assertEquals("FLATTRADE_LOGIN_STATE_INVALID",
            FlattradeOwnerController.callbackFailureCode("FLATTRADE_LOGIN_STATE_INVALID"));
        assertEquals("FLATTRADE_CALLBACK_UNCLASSIFIED",
            FlattradeOwnerController.callbackFailureCode("provider-secret"));
        assertEquals("FLATTRADE_CALLBACK_UNCLASSIFIED",
            FlattradeOwnerController.callbackFailureCode(null));
    }

    @Test void callbackFailureIsSanitized() {
        doThrow(new FlattradePiClient.ProviderFailure("synthetic-error")).when(session).complete("cookie","code");
        var result = controller.callback("cookie","code");
        assertEquals(HttpStatus.BAD_REQUEST, result.getStatusCode());
        assertFalse(result.getBody().contains("synthetic-error"));
    }
}
