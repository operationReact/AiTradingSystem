package in.aitradingsystem.provider.upstox;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.marketdata.MarketSession;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UpstoxIndexDisplayCacheTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static MarketSession session(LocalDate d) {
        return new MarketSession(d, d.atTime(9, 15).atZone(IST), d.atTime(15, 30).atZone(IST), true);
    }

    private static UpstoxAnalyticsSource.Candle bar(LocalDate d, String close) {
        var c = new BigDecimal(close);
        return new UpstoxAnalyticsSource.Candle(d.atStartOfDay(IST).toInstant(), c, c, c, c, 0, 0);
    }

    @Test void buildsLatestCompletedCloseWithChangeFromPreviousSession() {
        var fri = LocalDate.of(2026, 12, 18); var thu = LocalDate.of(2026, 12, 17);
        var row = UpstoxIndexDisplayCache.build("NIFTY50", "Nifty 50",
            List.of(bar(LocalDate.of(2026, 12, 16), "25000"), bar(thu, "25200"), bar(fri, "25452")),
            session(fri), session(thu)).orElseThrow();
        assertEquals(0, new BigDecimal("25452").compareTo(row.ltp()));
        assertEquals(0, new BigDecimal("1.00").compareTo(row.changePct()));
        assertEquals("LAST_CLOSE", row.freshness());
        assertEquals(UpstoxIndexDisplayCache.DAILY_SOURCE, row.source());
        assertEquals(session(fri).close().toInstant(), row.exchangeAt());
    }

    @Test void missingSessionBarGivesNoRow() {
        var fri = LocalDate.of(2026, 12, 18); var thu = LocalDate.of(2026, 12, 17);
        assertTrue(UpstoxIndexDisplayCache.build("NIFTY50", "Nifty 50", List.of(bar(fri, "25452")),
            session(fri), session(thu)).isEmpty());
    }

    @Test void parsesOnlyExpectedRecentIndexSnapshots() throws Exception {
        var now = Instant.parse("2026-12-21T05:00:00Z");
        var json = new ObjectMapper().readTree("""
            {"NSE_INDEX:Nifty 50":{"instrument_token":"NSE_INDEX|Nifty 50","last_price":25510.5,"timestamp":"2026-12-21T10:29:50.000+05:30"},
             "NSE_INDEX:Nifty Bank":{"instrument_token":"NSE_INDEX|Nifty Bank","last_price":62000,"timestamp":"2026-12-21T10:00:00.000+05:30"},
             "NSE_EQ:X":{"instrument_token":"NSE_EQ|X","last_price":10,"timestamp":"2026-12-21T10:29:50.000+05:30"}}""");
        var snaps = UpstoxAnalyticsSource.parseIndexSnapshots(json, Set.of("NSE_INDEX|Nifty 50", "NSE_INDEX|Nifty Bank"), now);
        assertEquals(Set.of("NSE_INDEX|Nifty 50"), snaps.keySet(), "stale and unexpected rows are dropped");
    }
}
