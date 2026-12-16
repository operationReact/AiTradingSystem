package in.aitradingsystem.provider.trendlyne;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.ExecutionException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneTransportCompatibilityTest {
    @Test void usesWorkingReferenceTransportWithoutChangingRedirectPolicy() {
        var client=TrendlyneMcpDiscovery.buildClient();
        assertEquals(HttpClient.Version.HTTP_1_1,client.version());
        assertEquals(HttpClient.Redirect.NEVER,client.followRedirects());
        assertEquals(java.time.Duration.ofSeconds(10),client.connectTimeout().orElseThrow());
    }

    @Test void distinguishesTransportFailuresWithoutLeakingMessages() {
        assertEquals("TLS_HANDSHAKE_FAILURE",TrendlyneMcpDiscovery.transportReason(
            new ExecutionException(new SSLHandshakeException("sensitive message"))));
        assertEquals("CONNECT_TIMEOUT",TrendlyneMcpDiscovery.transportReason(
            new HttpConnectTimeoutException("sensitive message")));
        assertEquals("RESPONSE_TIMEOUT",TrendlyneMcpDiscovery.transportReason(
            new ExecutionException(new HttpTimeoutException("sensitive message"))));
        assertEquals("DNS_FAILURE",TrendlyneMcpDiscovery.transportReason(
            new UnknownHostException("sensitive message")));
        assertEquals("TRANSPORT_OR_DECODE_FAILURE",TrendlyneMcpDiscovery.transportReason(
            new RuntimeException("sensitive message")));
    }
}
