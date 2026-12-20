package in.aitradingsystem.tradingrooms;

import java.time.*;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Event-risk window from operator-attested events. Short-premium and tail-risk
 * structures are not opened when a relevant event falls between now and the
 * basket's expiry (inclusive). Long premium is allowed: its loss is the premium.
 * No events recorded means "no known event", which the API reports as such.
 */
final class MindOptionEventGate {
    private MindOptionEventGate() {}
    static final Set<String> KINDS=Set.of("RBI_POLICY","UNION_BUDGET","FOMC","CPI_INDIA","GDP_INDIA","EARNINGS",
        "DIVIDEND","CORPORATE_ACTION","ELECTION_RESULT","INDEX_REBALANCE","OTHER");
    /** Stock-specific kinds never apply to an index, and vice versa only market-wide kinds apply to every underlying. */
    static final Set<String> SHORT_PREMIUM=Set.of("strategy.STR-190","strategy.STR-194","strategy.STR-195","strategy.STR-191",
        "strategy.STR-185","strategy.STR-186","strategy.STR-188","strategy.STR-189","strategy.STR-196","strategy.STR-197");
    record Event(java.util.UUID id,String underlyingKey,LocalDate eventDate,Instant startsAt,String kind,String title,String sourceUrl) {}

    static List<Event> load(JdbcClient jdbc,Instant now,int days){
        LocalDate today=now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
        return jdbc.sql("""
            SELECT id,underlying_key,event_date,starts_at,kind,title,source_url FROM mind_option_event
            WHERE event_date>=:from AND event_date<=:to AND recorded_at<=:now ORDER BY event_date,kind,id LIMIT 200
            """).param("from",today).param("to",today.plusDays(days)).param("now",java.sql.Timestamp.from(now))
            .query((rs,i)->new Event(rs.getObject(1,java.util.UUID.class),rs.getString(2),rs.getObject(3,LocalDate.class),
                rs.getTimestamp(4)==null?null:rs.getTimestamp(4).toInstant(),rs.getString(5),rs.getString(6),rs.getString(7))).list();
    }

    /** First event that blocks this entry, or null. */
    static Event blocking(String strategy,String underlying,LocalDate today,LocalDate expiry,List<Event> events){
        if(!SHORT_PREMIUM.contains(strategy)||events==null||today==null||expiry==null)return null;
        for(var e:events){
            if(e==null||e.eventDate()==null||e.eventDate().isBefore(today)||e.eventDate().isAfter(expiry))continue;
            if(e.underlyingKey()==null||e.underlyingKey().equals(underlying))return e;
        }
        return null;
    }
}
