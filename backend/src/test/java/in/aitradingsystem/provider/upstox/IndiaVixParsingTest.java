package in.aitradingsystem.provider.upstox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class IndiaVixParsingTest {
    @Test void acceptOnlyFreshExactIndiaVixProviderSnapshot() throws Exception {
        var mapper=new ObjectMapper();
        var now=Instant.parse("2026-12-18T05:00:00Z");
        String json="""
            {"India VIX":{"instrument_token":"NSE_INDEX|India VIX","last_price":14.5,"timestamp":"2026-12-18T10:30:00+05:30"}}
            """;
        assertEquals(14.5,UpstoxAnalyticsSource.parseIndiaVix(mapper.readTree(json),now).orElseThrow().value().doubleValue());
        assertTrue(UpstoxAnalyticsSource.parseIndiaVix(mapper.readTree(json.replace("NSE_INDEX|India VIX","NSE_INDEX|Nifty 50")),now).isEmpty());
        assertTrue(UpstoxAnalyticsSource.parseIndiaVix(mapper.readTree(json),now.plusSeconds(121)).isEmpty());
    }
}
