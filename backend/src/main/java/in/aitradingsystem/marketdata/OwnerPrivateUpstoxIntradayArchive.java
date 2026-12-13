package in.aitradingsystem.marketdata;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Internal owner-private storage, independent of the Angel One collector. */
@Repository
public class OwnerPrivateUpstoxIntradayArchive {
    private final JdbcTemplate jdbc;
    public OwnerPrivateUpstoxIntradayArchive(JdbcTemplate jdbc){this.jdbc=jdbc;}

    private static void check(String owner,String isin,LocalDate day,Instant now){
        if(owner==null||owner.isBlank()||owner.length()>200||isin==null
                ||!isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")||day==null||now==null)
            throw new IllegalArgumentException("Invalid private archive identity");
    }

    List<LocalDate> attemptedDates(String owner,String isin,LocalDate from,LocalDate through,Instant now){
        check(owner,isin,from,now);
        return jdbc.query("""
            SELECT session_date FROM owner_private_upstox_intraday_attempt
            WHERE owner_subject=? AND isin=? AND session_date BETWEEN ? AND ?
            ORDER BY attempted_at,session_date
            """,(rs,n)->rs.getObject(1,LocalDate.class),owner,isin,from,through);
    }

    boolean claim(String owner,String isin,LocalDate day,Instant now){
        check(owner,isin,day,now);
        return jdbc.query("""
            INSERT INTO owner_private_upstox_intraday_attempt
                (owner_subject,isin,session_date,attempted_at,status)
            VALUES (?,?,?,?,'RUNNING')
            ON CONFLICT(owner_subject,isin,session_date) DO UPDATE
            SET attempted_at=EXCLUDED.attempted_at,status='RUNNING',source_interval_minutes=NULL
            WHERE (owner_private_upstox_intraday_attempt.status='FAILED'
                   AND owner_private_upstox_intraday_attempt.attempted_at<?)
               OR (owner_private_upstox_intraday_attempt.status='RUNNING'
                   AND owner_private_upstox_intraday_attempt.attempted_at<?)
            RETURNING isin
            """,(rs,n)->rs.getString(1),owner,isin,day,now.atOffset(ZoneOffset.UTC),
                now.atOffset(ZoneOffset.UTC),
                now.minusSeconds(43200).atOffset(ZoneOffset.UTC)).size()==1;
    }

    @Transactional
    public void save(String owner,String isin,LocalDate day,Instant attempt,
            OwnerPrivateUpstoxIntradaySessionReader.Session session){
        check(owner,isin,day,attempt);
        int barCount=RelianceContinuousSession.fiveMinuteBars(day);
        if(session==null||!isin.equals(session.isin())||!day.equals(session.date())
                ||session.candles().size()!=barCount)
            throw new IllegalArgumentException("Incomplete or mismatched private session");
        // Lock the exact claimed session and reject stale workers before writes.
        int changed=jdbc.update("""
            UPDATE owner_private_upstox_intraday_attempt SET status='SUCCEEDED',source_interval_minutes=?
            WHERE owner_subject=? AND isin=? AND session_date=? AND attempted_at=? AND status='RUNNING'
            """,session.sourceIntervalMinutes(),owner,isin,day,attempt.atOffset(ZoneOffset.UTC));
        if(changed!=1)throw new IllegalStateException("Private session claim expired");
        var first=session.candles().getFirst();
        for(int j=0;j<barCount;j++){
            var c=session.candles().get(j);
            if(!OwnerPrivateUpstoxIntradaySessionReader.SOURCE.equals(c.source())
                    ||!first.tradingSymbol().equals(c.tradingSymbol())
                    ||!first.candleTime().plusSeconds(j*300L).equals(c.candleTime()))
                throw new IllegalArgumentException("Inconsistent private session");
            jdbc.update("""
                INSERT INTO owner_private_upstox_intraday_candle
                (owner_subject,isin,trading_symbol,session_date,candle_time,open_price,
                 high_price,low_price,close_price,volume,source,fetched_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,'UPSTOX_OWNER_PRIVATE',?)
                """,owner,isin,c.tradingSymbol(),day,c.candleTime().atOffset(ZoneOffset.UTC),
                    c.open(),c.high(),c.low(),c.close(),c.volume(),c.fetchedAt().atOffset(ZoneOffset.UTC));
        }
    }

    void fail(String owner,String isin,LocalDate day,Instant attempt){
        check(owner,isin,day,attempt);
        jdbc.update("""
            UPDATE owner_private_upstox_intraday_attempt SET status='FAILED'
            WHERE owner_subject=? AND isin=? AND session_date=? AND attempted_at=? AND status='RUNNING'
            """,owner,isin,day,attempt.atOffset(ZoneOffset.UTC));
    }
}
