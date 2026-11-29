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
