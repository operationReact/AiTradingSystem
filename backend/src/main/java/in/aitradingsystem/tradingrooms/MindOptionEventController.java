package in.aitradingsystem.tradingrooms;

import java.time.*;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Operator-curated event calendar for options risk (RBI policy, Budget, results...).
 * Each entry names its https source; the system never infers or scrapes events.
 * Identical re-submission is idempotent; a conflicting title for the same identity is refused.
 */
@RestController
@RequestMapping("/api/operator/mind/options/events")
@PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
public class MindOptionEventController {
    private final JdbcClient jdbc;
    private final Clock clock;
    public MindOptionEventController(JdbcClient jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}

    public record Input(LocalDate eventDate,Instant startsAt,String kind,String underlyingKey,String title,String sourceUrl){}
    public record Receipt(UUID id,String status){}

    static boolean valid(Input in,Instant now){
        if(in==null||in.eventDate()==null||in.kind()==null||in.title()==null||in.sourceUrl()==null)return false;
        LocalDate today=now.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
        return MindOptionEventGate.KINDS.contains(in.kind())
            &&!in.eventDate().isBefore(today.minusDays(7))&&!in.eventDate().isAfter(today.plusYears(1))
            &&in.title().strip().length()>=3&&in.title().length()<=160
            &&in.sourceUrl().matches("https://[A-Za-z0-9.-]+(/[^\\s]*)?")&&in.sourceUrl().length()<=400
            &&(in.underlyingKey()==null||in.underlyingKey().matches("(NSE_INDEX|BSE_INDEX)\\|[A-Za-z0-9 ._-]{1,80}|NSE_EQ\\|[A-Z0-9]{12}"))
            &&(in.startsAt()==null||in.startsAt().atZone(ZoneId.of("Asia/Kolkata")).toLocalDate().equals(in.eventDate()));
    }

    @PostMapping
    public Receipt attest(@RequestBody Input in,Authentication auth){
        Instant now=clock.instant();
        if(!valid(in,now))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid event");
        UUID id=UUID.randomUUID();
        int inserted=jdbc.sql("""
            INSERT INTO mind_option_event(id,underlying_key,event_date,starts_at,kind,title,source_url,attested_by,recorded_at)
            VALUES(:id,:underlying,:date,:starts,:kind,:title,:url,:actor,:at)
            ON CONFLICT (kind,event_date,COALESCE(underlying_key,'MARKET')) DO NOTHING
            """).param("id",id).param("underlying",in.underlyingKey(),java.sql.Types.VARCHAR).param("date",in.eventDate())
            .param("starts",in.startsAt()==null?null:java.sql.Timestamp.from(in.startsAt()),java.sql.Types.TIMESTAMP)
            .param("kind",in.kind()).param("title",in.title().strip()).param("url",in.sourceUrl())
            .param("actor",auth.getName()).param("at",java.sql.Timestamp.from(now)).update();
        if(inserted==1)return new Receipt(id,"RECORDED");
        var existing=jdbc.sql("""
            SELECT id FROM mind_option_event WHERE kind=:kind AND event_date=:date
              AND COALESCE(underlying_key,'MARKET')=COALESCE(CAST(:underlying AS VARCHAR),'MARKET') AND title=:title AND source_url=:url
            """).param("kind",in.kind()).param("date",in.eventDate()).param("underlying",in.underlyingKey(),java.sql.Types.VARCHAR)
            .param("title",in.title().strip()).param("url",in.sourceUrl()).query(UUID.class).optional();
        if(existing.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT,"Different event already recorded for this identity");
        return new Receipt(existing.get(),"ALREADY_RECORDED");
    }

    @GetMapping
    public List<MindOptionEventGate.Event> upcoming(@RequestParam(value="days",defaultValue="30") int days){
        if(days<1||days>366)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid window");
        return MindOptionEventGate.load(jdbc,clock.instant(),days);
    }
}
