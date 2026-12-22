package in.aitradingsystem.provider.upstox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.http.HttpResponse;
import java.net.http.WebSocketHandshakeException;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class UpstoxFeedFailureTest {
    @Test
    void reportsOnlyTheHandshakeStatus() {
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(403);
        assertThat(UpstoxFeedFailure.describe(new CompletionException(new WebSocketHandshakeException(response))))
            .isEqualTo("HANDSHAKE_HTTP_403");
    }

    @Test
    void neverExposesMessagesThatMayCarryOneUseUrls() {
        var failure = new CompletionException(new java.io.IOException("wss://host/path?code=secret"));
        assertThat(UpstoxFeedFailure.describe(failure)).isEqualTo("IOException");
        assertThat(UpstoxFeedFailure.describe(null)).isEqualTo("NO_SOCKET");
    }
}
