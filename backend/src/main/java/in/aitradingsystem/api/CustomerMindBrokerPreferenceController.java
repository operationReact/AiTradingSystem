package in.aitradingsystem.api;

import in.aitradingsystem.mind.MindBrokerPreferenceService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindBrokerPreferenceController {
    private final MindBrokerPreferenceService service;
    private final CustomerIdentityStore identities;
    private final in.aitradingsystem.mind.MindExecutionRoutePlanner routing;
    private final String ownerSubject;
    public CustomerMindBrokerPreferenceController(MindBrokerPreferenceService service,
            CustomerIdentityStore identities,
            in.aitradingsystem.mind.MindExecutionRoutePlanner routing,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject) {
        this.service=service; this.identities=identities; this.ownerSubject=ownerSubject; this.routing=routing;
    }

    @GetMapping("/broker-preference")
    public ResponseEntity<MindBrokerPreferenceService.Preference> get(Authentication auth) {
        return noStore(service.get(owner(auth)));
    }

    @PostMapping("/broker-preference")
    public ResponseEntity<MindBrokerPreferenceService.Preference> save(Authentication auth,
            @RequestBody MindBrokerPreferenceService.Preference preference) {
        return noStore(service.save(owner(auth),preference));
    }

    @GetMapping("/broker-context")
    public ResponseEntity<MindBrokerPreferenceService.Context> context(Authentication auth) {
        return noStore(service.context(owner(auth)));
    }

    @GetMapping("/execution-routing")
    public ResponseEntity<in.aitradingsystem.mind.MindExecutionRoutePlanner.Configuration> executionRouting(Authentication auth) {
        return noStore(routing.configuration(owner(auth)));
    }

    private UUID owner(Authentication auth) {
        if (ownerSubject.isBlank() || !(auth instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getToken().getIssuer()==null
                || jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status()) && "CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
    }

    private static <T> ResponseEntity<T> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
