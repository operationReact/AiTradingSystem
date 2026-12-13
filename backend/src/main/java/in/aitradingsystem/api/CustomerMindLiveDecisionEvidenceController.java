package in.aitradingsystem.api;

import in.aitradingsystem.mind.MindLiveDecisionEvidenceService;
import in.aitradingsystem.mind.MindExecutionRoutePlanner;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only execution evidence. These endpoints never create or dispatch orders. */
@RestController
@RequestMapping("/api/customer/mind/v1/live-decisions")
public final class CustomerMindLiveDecisionEvidenceController {
    private final MindLiveDecisionEvidenceService evidence;
    private final CustomerIdentityStore identities;
    private final String ownerSubject;

    public CustomerMindLiveDecisionEvidenceController(MindLiveDecisionEvidenceService evidence,
            CustomerIdentityStore identities,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject){
        this.evidence=evidence;this.identities=identities;this.ownerSubject=ownerSubject;
    }

    @GetMapping
    public ResponseEntity<MindLiveDecisionEvidenceService.Snapshot> recent(Authentication auth,
            @RequestParam(name="limit",defaultValue="50") int limit){
        owner(auth);
        if(limit<1||limit>100)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Limit must be 1 to 100");
        return noStore(evidence.recent(limit));
    }

    @GetMapping("/{signalId}/qualification")
    public ResponseEntity<MindExecutionRoutePlanner.Plan> qualify(Authentication auth,
            @PathVariable("signalId") UUID signalId,@RequestParam("roomId") UUID roomId){
        return noStore(evidence.qualify(owner(auth),roomId,signalId));
    }

    private UUID owner(Authentication auth){
        if(ownerSubject.isBlank()||!(auth instanceof JwtAuthenticationToken jwt)
                ||!ownerSubject.equals(jwt.getToken().getSubject())||jwt.getToken().getIssuer()==null
                ||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
                .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
                .map(CustomerIdentityStore.CustomerAccount::id)
                .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
    }

    private static <T> ResponseEntity<T> noStore(T value){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
