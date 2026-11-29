package in.aitradingsystem.delivery;

import in.aitradingsystem.user.CustomerIdentityStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Only the exact configured owner may read private engineering progress. */
@RestController
public class CustomerTradingDeliveryProgressController {
    private final TradingDeliveryProgressService service;
    private final CustomerIdentityStore identities;
    private final String ownerSubject;
    public CustomerTradingDeliveryProgressController(TradingDeliveryProgressService service,
        CustomerIdentityStore identities, @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.service=service; this.identities=identities; this.ownerSubject=ownerSubject;
    }
    @GetMapping("/api/customer/mind/v1/delivery-progress")
    public ResponseEntity<TradingDeliveryProgressService.Snapshot> read(Authentication authentication) {
        if(ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt) ||
            !ownerSubject.equals(jwt.getToken().getSubject()) ||
            jwt.getToken().getIssuer()==null ||
            jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        }
        var owner=identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.ownerSnapshot(ownerSubject,owner.id()));
    }
}
