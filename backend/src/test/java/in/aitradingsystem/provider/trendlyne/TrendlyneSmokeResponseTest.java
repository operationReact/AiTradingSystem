package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneSmokeResponseTest {
    private final ObjectMapper json = new ObjectMapper();
    @Test void acceptsNumericObservationForExactStock() throws Exception {
        assertTrue(TrendlynePersonalRuntimeSmokeTest.containsRequestedMetric(
            json.readTree("{\"data\":[{\"nse_code\":\"INFY\",\"roea\":25.4}]}")));
        assertFalse(TrendlynePersonalRuntimeSmokeTest.containsRequestedMetric(
            json.readTree("{\"data\":[{\"nse_code\":\"INFY\",\"roea\":null}]}")));
        assertFalse(TrendlynePersonalRuntimeSmokeTest.containsRequestedMetric(
            json.readTree("{\"data\":[{\"nse_code\":\"TCS\",\"roea\":25.4}]}")));
    }
    @Test void acceptsMarkdownNumericCellButNotMissingValue() {
        String header="| Symbol | ROE Annual % |\n|---|---|\n";
        assertTrue(TrendlynePersonalRuntimeSmokeTest.numericTable(header+"| INFY | 25.4% |"));
        assertFalse(TrendlynePersonalRuntimeSmokeTest.numericTable(header+"| INFY | N/A |"));
        assertFalse(TrendlynePersonalRuntimeSmokeTest.numericTable(header+"| TCS | 25.4 |"));
        assertFalse(TrendlynePersonalRuntimeSmokeTest.numericTable("INFY ROE unavailable"));
    }
    @Test void acceptsPlainMarkdownEnvelope() {
        var envelope=json.createObjectNode();
        envelope.putArray("content").addObject().put("type","text")
            .put("text","| Symbol | ROE Annual % |\n|---|---|\n| INFY | 25.4 |");
        assertTrue(TrendlynePersonalRuntimeSmokeTest.containsRequestedMetric(
            TrendlynePersonalRuntimeSmokeTest.payload(envelope)));
    }
    @Test void rejectsProviderErrorEvenWithData() {
        var envelope=json.createObjectNode();
        envelope.putObject("structuredContent").put("status","error").put("error","synthetic");
        assertThrows(IllegalStateException.class,()->TrendlynePersonalRuntimeSmokeTest.payload(envelope));
    }
}
