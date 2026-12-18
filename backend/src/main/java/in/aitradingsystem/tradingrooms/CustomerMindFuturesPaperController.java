package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only virtual futures history. No order submission endpoint. */
@RestController
@RequestMapping("/api/customer/trading-rooms/{roomId}/mind/futures/paper-history")
@ConditionalOnProperty(name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},
    havingValue="true")
public class CustomerMindFuturesPaperController {
    private final MindFuturesPaperService paper;
    private final CustomerIdentityStore identities;
    public CustomerMindFuturesPaperController(MindFuturesPaperService paper,CustomerIdentityStore identities) {
        this.paper=paper;this.identities=identities;
    }
    @GetMapping
    public ResponseEntity<List<MindFuturesPaperService.History>> history(@PathVariable UUID roomId,
            Authentication authentication) {
        if(!(authentication instanceof JwtAuthenticationToken token)
                ||token.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Customer required");
        UUID owner=identities.find("cognito",token.getToken().getIssuer().toString(),
            token.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Customer account not linked"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(paper.history(owner,roomId));
    }
}
