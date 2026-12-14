package in.aitradingsystem.api;

import in.aitradingsystem.marketdata.MindHistoryIngestionService;
import in.aitradingsystem.user.CustomerIdentityStore;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/customer/mind/v1/history-ingestion")
public class CustomerMindHistoryIngestionController {
    private final MindHistoryIngestionService ingestion;
    private final CustomerIdentityStore identities;
    public CustomerMindHistoryIngestionController(MindHistoryIngestionService ingestion,CustomerIdentityStore identities){
        this.ingestion=ingestion;this.identities=identities;
    }
    private void owner(Authentication auth){
        if(!(auth instanceof JwtAuthenticationToken jwt)||!ingestion.authorizes(jwt.getToken().getSubject())
                ||jwt.getToken().getIssuer()==null||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority()))
                ||identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
                    .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role())).isEmpty())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
    }
    @GetMapping public ResponseEntity<MindHistoryIngestionService.Snapshot> snapshot(Authentication auth){
        owner(auth);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ingestion.snapshot());
    }
    @GetMapping(value="/research/{instrumentId}",produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> research(Authentication auth,@PathVariable long instrumentId){
        owner(auth);
        return ingestion.extendedResearchResult(instrumentId)
                .map(value->ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(MediaType.APPLICATION_JSON).body(value))
                .orElseGet(()->ResponseEntity.notFound().build());
    }
    @PostMapping("/start") public ResponseEntity<MindHistoryIngestionService.Snapshot> start(Authentication auth){
        owner(auth);try{ingestion.start();}catch(IllegalStateException ex){throw new ResponseStatusException(HttpStatus.CONFLICT,"History source unavailable");}
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ingestion.snapshot());
    }
    @GetMapping(value="/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(Authentication auth){
        owner(auth);return ResponseEntity.ok().header("X-Accel-Buffering","no").cacheControl(CacheControl.noStore()).body(ingestion.subscribe());
    }
}
