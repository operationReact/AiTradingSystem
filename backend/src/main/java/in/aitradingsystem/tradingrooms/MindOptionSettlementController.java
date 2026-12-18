package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/** Operator attests a report's expiry-day NIFTY underlying settlement value.
 * This is not an automatic NSE download or an independently authenticated exchange receipt. */
@RestController
@RequestMapping("/api/operator/mind/options/settlements")
@PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
public class MindOptionSettlementController {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final JdbcClient jdbc;
    private final Clock clock;
    public MindOptionSettlementController(JdbcClient jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}
    /** underlyingKey/underlyingSymbol default to NIFTY; other cash-settled indices must name both. */
    public record Input(LocalDate expiry,BigDecimal underlyingPrice,String sourceFile,String sourceSha256,
                        String underlyingKey,String underlyingSymbol){
        public Input(LocalDate expiry,BigDecimal underlyingPrice,String sourceFile,String sourceSha256){
            this(expiry,underlyingPrice,sourceFile,sourceSha256,null,null);
        }
        String key(){return underlyingKey==null?FnoLongOptionCrossoverV1.UNDERLYING:underlyingKey;}
        String symbol(){return underlyingSymbol==null?"NIFTY":underlyingSymbol;}
    }
    public record Receipt(LocalDate expiry,String status){}
    static boolean expired(LocalDate expiry,Instant now){
        return expiry!=null&&!now.isBefore(expiry.atTime(15,40).atZone(IST).toInstant());
    }
    static boolean valid(Input input,Instant now){
        return input!=null&&expired(input.expiry(),now)&&input.underlyingPrice()!=null
            &&input.underlyingPrice().signum()>0&&input.underlyingPrice().scale()<=4
            &&input.underlyingPrice().compareTo(new BigDecimal("10000000"))<0
            &&("FOSett_prce_"+input.expiry().format(DateTimeFormatter.ofPattern("ddMMyyyy"))+".csv").equals(input.sourceFile())
            &&input.sourceSha256()!=null&&input.sourceSha256().matches("[0-9a-f]{64}")
            // Only index options are cash settled; stock options settle physically.
            &&input.key().matches("(NSE|BSE)_INDEX\\|[A-Za-z0-9 ._-]{1,80}")&&input.symbol().matches("[A-Z0-9&_-]{1,40}")
            &&(input.underlyingKey()==null)==(input.underlyingSymbol()==null);
    }
    @PostMapping
    public Receipt attest(@RequestBody Input input,Authentication authentication){
        Instant now=clock.instant();
        if(!valid(input,now))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid expiry settlement attestation");
        int inserted=jdbc.sql("""
            INSERT INTO mind_option_nifty_settlement(underlying_key,underlying_symbol,expiry,underlying_price,source_file,source_sha256,attested_by,recorded_at)
            VALUES(:underlying,:symbol,:expiry,:price,:file,:sha,:actor,:at) ON CONFLICT(underlying_key,expiry) DO NOTHING
            """).param("underlying",input.key()).param("symbol",input.symbol()).param("expiry",input.expiry()).param("price",input.underlyingPrice())
            .param("file",input.sourceFile()).param("sha",input.sourceSha256())
            .param("actor",authentication.getName()).param("at",java.sql.Timestamp.from(now)).update();
        if(inserted==0){
            boolean same=jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM mind_option_nifty_settlement WHERE underlying_key=:underlying AND expiry=:expiry
                   AND underlying_symbol=:symbol AND underlying_price=:price AND source_file=:file AND source_sha256=:sha)
                """).param("underlying",input.key()).param("symbol",input.symbol()).param("expiry",input.expiry()).param("price",input.underlyingPrice())
                .param("file",input.sourceFile()).param("sha",input.sourceSha256()).query(Boolean.class).single();
            if(!same)throw new ResponseStatusException(HttpStatus.CONFLICT,"Settlement receipt already exists; reconciliation required");
        }
        return new Receipt(input.expiry(),inserted==1?"ATTESTED":"ALREADY_ATTESTED");
    }
}
