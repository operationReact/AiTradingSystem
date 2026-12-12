package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Explicit ADMIN-only shared historical import on the existing single-node
 * PAPER deployment. Off unless deliberately configured. No user credentials,
 * private history, rights grants, order dispatch or certification.
 */
@RestController
@RequestMapping("/api/admin/model-governance/intraday-research")
@PreAuthorize("hasRole('ADMIN')")
@ConditionalOnProperty(name="MINTTICK_SHARED_INTRADAY_IMPORT_ENABLED", havingValue="true")
public class SharedIntradayImportController {
    private final SharedIntradayWindowCoordinator coordinator;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private Instant retryAfter=Instant.EPOCH;
    private boolean running;

    public record Request(long instrumentId, String upstoxKey, LocalDate from, LocalDate through){}
    public record Receipt(int expectedSessions,int completedSessions,long inserted,long unchanged){}

    @Autowired
    public SharedIntradayImportController(UpstoxAnalyticsSource source, GoldenSourceRightsRepository rights,
            GoldenListingIdentityRepository identities, InstrumentMasterService instruments,
            MarketSessionCalendar calendar, Clock clock, JdbcTemplate jdbc, PlatformTransactionManager tx){
        this(new SharedIntradayWindowCoordinator(new SharedUpstoxIntradaySessionStore(jdbc,
                new TransactionTemplate(tx),new SharedUpstoxIntradaySessionReader(source,rights,
                identities,instruments,calendar,clock)),calendar,clock),calendar,clock);
    }

    SharedIntradayImportController(SharedIntradayWindowCoordinator coordinator,
            MarketSessionCalendar calendar,Clock clock){
        this.coordinator=coordinator;this.calendar=calendar;this.clock=clock;
    }

    @PostMapping("/import-history")
    public ResponseEntity<Receipt> importHistory(@RequestBody Request r){
        if(r==null||r.instrumentId()<1||r.upstoxKey()==null||!r.upstoxKey().matches("NSE_EQ\\|[A-Z0-9]{12}")
                ||r.from()==null||r.through()==null||r.from().isAfter(r.through())
                ||ChronoUnit.DAYS.between(r.from(),r.through())>150
                ||!r.through().isBefore(LocalDate.now(clock.withZone(ZoneId.of("Asia/Kolkata")))))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid bounded historical request");
        // Exactly one preliminary 80-session research window per invocation.
        if(calendar.expectedSessionDates(r.from(),r.through(),HistoricalCandleInterval.FIVE_MINUTE).size()!=80)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Exactly 80 sessions required");
        synchronized(this){
            if(running||clock.instant().isBefore(retryAfter))
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Historical import busy or cooling down");
            running=true;
            retryAfter=clock.instant().plus(Duration.ofMinutes(5));
        }
        try{
            var result=coordinator.importWindow(r.instrumentId(),r.upstoxKey(),r.from(),r.through());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Receipt(
                    result.expectedSessions(),result.completedSessions(),result.inserted(),result.unchanged()));
        }catch(MarketDataException ex){
            // Do not expose raw upstream error text. Keep existing source rights,
            // identity, quality and conflict gates authoritative.
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Historical import rejected");
        }finally{
            synchronized(this){running=false;}
        }
    }
}
