package in.aitradingsystem.provider.upstox;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UpstoxPreviousEquityMinutesTest {
    private static final String KEY="NSE_EQ|INE002A01018";
    private static final Instant MINUTE=Instant.parse("2026-12-14T03:45:00Z");
    @Test void acceptsOnlyExactPreviousMinuteAndNeverCurrentCandle() throws Exception {
        var mapper=new ObjectMapper();
        var rows=mapper.createObjectNode();
        var row=rows.putObject("provider-symbol");
        row.put("instrument_token",KEY);
        var p=row.putObject("prev_ohlc");
        p.put("ts",MINUTE.toEpochMilli());p.put("open",100);p.put("high",110);
        p.put("low",90);p.put("close",105);p.put("volume",1000);
        row.putObject("live_ohlc").put("ts",MINUTE.plusSeconds(60).toEpochMilli()).put("volume",7777);
        var result=UpstoxAnalyticsSource.parsePreviousEquityMinutes(rows,Set.of(KEY),MINUTE);
        assertEquals(1,result.size());
        assertEquals(1000,result.getFirst().volume());
        assertEquals(MINUTE,result.getFirst().start());
        assertTrue(UpstoxAnalyticsSource.parsePreviousEquityMinutes(rows,Set.of(KEY),MINUTE.plusSeconds(60)).isEmpty());
        p.remove("volume");
        assertTrue(UpstoxAnalyticsSource.parsePreviousEquityMinutes(rows,Set.of(KEY),MINUTE).isEmpty());
    }
}
