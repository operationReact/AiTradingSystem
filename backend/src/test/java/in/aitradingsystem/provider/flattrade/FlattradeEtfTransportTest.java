package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeEtfTransportTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlattradePiClient.Session session = new FlattradePiClient.Session("TEST01", "synthetic-token");
    private FlattradePiClient.Submission submit(FlattradePiClient client) {
        return client.submitEtfDelivery(session, "NSE", "TESTETF-EQ", 2, new BigDecimal("65.50"), "mint-test-001");
    }

    @Test void submitsExactlyOnceAndParsesAcknowledgementNotFill() {
        var count = new AtomicInteger();
        var client = new FlattradePiClient(json, (url, body) -> {
            count.incrementAndGet();
            assertTrue(url.endsWith("/PlaceOrder"));
            assertTrue(body.contains("\"prd\":\"C\""));
            assertTrue(body.contains("\"trantype\":\"B\""));
            assertTrue(body.endsWith("&jKey=synthetic-token"));
            return "{\"stat\":\"Ok\",\"norenordno\":\"123456789\"}";
        });
        var result = submit(client);
        assertEquals(FlattradePiClient.SubmissionState.ACKNOWLEDGED, result.state());
        assertEquals("123456789", result.brokerOrderId());
        assertEquals(1, count.get());
    }

    @Test void rejectsExplicitProviderRefusal() {
        var result = submit(new FlattradePiClient(json, (url, body) -> "{\"stat\":\"Not_Ok\",\"emsg\":\"rejected\"}"));
        assertEquals(FlattradePiClient.SubmissionState.REJECTED, result.state());
        assertNull(result.brokerOrderId());
    }

    @Test void uncertainResponsesAreNotRetried() {
        for (String response : new String[]{"{}", "{\"stat\":\"Ok\"}", "invalid-json", "{\"stat\":\"Not_Ok\",\"norenordno\":\"123\"}"}) {
            var count = new AtomicInteger();
            var result = submit(new FlattradePiClient(json, (url, body) -> { count.incrementAndGet(); return response; }));
            assertEquals(FlattradePiClient.SubmissionState.UNKNOWN, result.state());
            assertEquals(1, count.get());
        }
        var count = new AtomicInteger();
        var result = submit(new FlattradePiClient(json, (url, body) -> {
            count.incrementAndGet();
            throw new IOException("synthetic connection failure");
        }));
        assertEquals(FlattradePiClient.SubmissionState.UNKNOWN, result.state());
        assertEquals(1, count.get());
    }
}
