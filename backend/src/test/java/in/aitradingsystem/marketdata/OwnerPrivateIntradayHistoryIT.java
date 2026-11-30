package in.aitradingsystem.marketdata;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

class OwnerPrivateIntradayHistoryIT extends AbstractPostgresIT {
    @Autowired OwnerPrivateIntradayRepository repository;
    @Autowired JdbcTemplate jdbc;

    @Test void incompleteWindowCanResumeButCompletedWindowIsNeverReclaimed() {
        String owner="history-it-"+UUID.randomUUID();
        String other=owner+"-other";
        String token="2885";
        String interval="FIVE_MINUTE";
        LocalDate day=LocalDate.of(2026,11,19);
        Instant now=Instant.parse("2026-11-20T11:00:00Z");
        var first=bar("2026-11-19T03:45:00Z");
        var second=bar("2026-11-19T03:50:00Z");
        try {
            assertTrue(repository.claimHistory(owner,token,interval,day,day,now));
            assertFalse(repository.claimHistory(owner,token,interval,day,day,now));
            assertTrue(repository.claimHistory(other,token,interval,day,day,now));
            repository.saveHistory(owner,token,"RELIANCE-EQ",interval,day,day,now,List.of(first),2,1);
            assertEquals("INCOMPLETE",status(owner));
            assertEquals(1,count(owner));
            assertEquals(0,count(other));
            assertFalse(repository.claimHistory(owner,token,interval,day,day,now.plus(Duration.ofHours(1))));
            Instant resumed=now.plus(Duration.ofHours(13));
            assertTrue(repository.claimHistory(owner,token,interval,day,day,resumed));
            assertThrows(IllegalStateException.class,()->repository.saveHistory(
                owner,token,"RELIANCE-EQ",interval,day,day,now,List.of(first),2,1));
            repository.saveHistory(owner,token,"RELIANCE-EQ",interval,day,day,resumed,List.of(first,second),2,2);
            assertEquals("SUCCEEDED",status(owner));
            assertEquals(2,count(owner));
            assertFalse(repository.claimHistory(owner,token,interval,day,day,resumed.plus(Duration.ofDays(2))));
            repository.failHistory(other,token,interval,day,day,now,"HTTP_403");
            assertEquals("FAILED",status(other));
            assertEquals("HTTP_403",jdbc.queryForObject(
                "SELECT error_code FROM owner_private_intraday_history_window WHERE owner_subject=?",String.class,other));
        } finally {
            jdbc.update("DELETE FROM owner_private_intraday_history_window WHERE owner_subject IN (?,?)",owner,other);
            jdbc.update("DELETE FROM owner_private_intraday_candle WHERE owner_subject IN (?,?)",owner,other);
        }
    }

    @Test void cursorPaginationReturnsEveryCandleOnceAcrossBoundaries() {
        for (int total : new int[]{499, 500, 501, 1050}) {
            String owner = "page-it-" + total + "-" + UUID.randomUUID();
            String token = "2885";
            String interval = "FIVE_MINUTE";
            Instant base = Instant.parse("2026-11-12T03:45:00Z");
            Instant from = Instant.parse("2026-11-12T00:00:00Z");
            Instant until = Instant.parse("2027-01-01T00:00:00Z");
            try {
                for (int i = 0; i < total; i++) insertCandle(owner, token, interval, base.plusSeconds(300L * i));
                assertEquals((long) total,
                    repository.countCandles(owner, token, interval, from, until),
                    "countCandles for " + total);
                var seen = new java.util.ArrayList<Instant>();
                Instant cursor = null;
                int pages = 0;
                boolean hasNext = true;
                while (hasNext) {
                    var slice = repository.candles(owner, token, interval, from, until, cursor, 500);
                    pages++;
                    assertTrue(slice.items().size() <= 500);
                    for (var c : slice.items()) seen.add(c.candleTime());
                    hasNext = slice.hasNext();
                    if (!slice.items().isEmpty()) cursor = slice.items().getLast().candleTime();
                    assertTrue(pages <= 5, "runaway pagination for " + total);
                }
                // Every candle exactly once, strictly ascending, no gaps or duplicates.
                assertEquals(total, seen.size(), "row count for " + total);
                assertEquals(total, new java.util.HashSet<>(seen).size(), "duplicates for " + total);
                for (int i = 1; i < seen.size(); i++) {
                    assertTrue(seen.get(i).isAfter(seen.get(i - 1)), "ordering for " + total);
                }
                assertEquals(base, seen.getFirst());
                assertEquals(base.plusSeconds(300L * (total - 1)), seen.getLast());
                // The pageSize+1 read detects a further page without a trailing empty fetch,
                // so the page count is exactly ceil(total / 500) even on exact multiples.
                int expectedPages = (total + 499) / 500;
                assertEquals(expectedPages, pages, "page count for " + total);
            } finally {
                jdbc.update("DELETE FROM owner_private_intraday_candle WHERE owner_subject=?", owner);
            }
        }
    }

    private void insertCandle(String owner, String token, String interval, Instant at) {
        jdbc.update("""
            INSERT INTO owner_private_intraday_candle
              (owner_subject,exchange,symbol_token,trading_symbol,interval,candle_time,
               open_price,high_price,low_price,close_price,volume,source,fetched_at)
            VALUES (?,'NSE',?,?,?,?,?,?,?,?,?,'ANGEL_ONE_OWNER_PRIVATE',?)
            """, owner, token, "RELIANCE-EQ", interval,
            java.time.OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC),
            BigDecimal.valueOf(100), BigDecimal.valueOf(110), BigDecimal.valueOf(90),
            BigDecimal.valueOf(105), 1000L,
            java.time.OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC));
    }

    private String status(String owner) {
        return jdbc.queryForObject("SELECT status FROM owner_private_intraday_history_window WHERE owner_subject=?",
            String.class,owner);
    }

    private int count(String owner) {
        return jdbc.queryForObject("SELECT count(*) FROM owner_private_intraday_candle WHERE owner_subject=?",
            Integer.class,owner);
    }

    private HistoricalCandleParser.CandleValues bar(String timestamp) {
        return new HistoricalCandleParser.CandleValues(Instant.parse(timestamp),
            BigDecimal.valueOf(100),BigDecimal.valueOf(110),BigDecimal.valueOf(90),BigDecimal.valueOf(105),1000);
    }
}
