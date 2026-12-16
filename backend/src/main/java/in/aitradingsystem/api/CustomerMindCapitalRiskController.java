package in.aitradingsystem.api;

import in.aitradingsystem.mind.MindBrokerCapitalObservation;
import in.aitradingsystem.mind.MindBrokerPreferenceService;
import in.aitradingsystem.margin.OrderAffordabilityService;
import in.aitradingsystem.tradingrooms.MindOwnerCapitalRiskService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only PAPER policy evidence and broker advisory reads. No order
 * endpoint, automatic approval, or trading-mode mutation.
 */
@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindCapitalRiskController {
    private final MindOwnerCapitalRiskService risk;
    private final MindBrokerCapitalObservation broker;
    private final MindBrokerPreferenceService preferences;
    private final OrderAffordabilityService affordability;
    private final CustomerIdentityStore identities;
    private final String ownerSubject;
    public CustomerMindCapitalRiskController(MindOwnerCapitalRiskService risk,
            MindBrokerCapitalObservation broker,MindBrokerPreferenceService preferences,
            OrderAffordabilityService affordability,CustomerIdentityStore identities,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject){
        this.risk=risk;this.broker=broker;this.preferences=preferences;
        this.affordability=affordability;this.identities=identities;this.ownerSubject=ownerSubject;
    }
    @GetMapping("/capital-risk")
    public ResponseEntity<MindOwnerCapitalRiskService.Report> risk(Authentication auth){
        return noStore(risk.inspect(owner(auth)));
    }
    @GetMapping("/broker-capital")
    public ResponseEntity<MindBrokerCapitalObservation.Observation> broker(Authentication auth){
        return noStore(broker.observe(owner(auth)));
    }
    @PostMapping("/capital-policy/approve")
    public ResponseEntity<MindOwnerCapitalRiskService.Approval> approve(Authentication auth,
            @RequestBody MindOwnerCapitalRiskService.ApprovalRequest request){
        return noStore(risk.approve(owner(auth),request));
    }
    @PostMapping("/capital-policy/revoke")
    public ResponseEntity<Void> revoke(Authentication auth){
        risk.revoke(owner(auth));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    @PostMapping("/broker-margin-preview")
    public ResponseEntity<OrderAffordabilityService.Result> margin(Authentication auth,
            @RequestBody OrderAffordabilityService.Request request){
        UUID owner=owner(auth);
        var p=preferences.get(owner);
        if(p==null||!p.valid()||request==null||request.broker()==null
                ||!p.defaultBroker().equals(request.broker().name()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Selected broker margin contract unavailable");
        if(request.broker()!=OrderAffordabilityService.Broker.UPSTOX)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Order margin contract not verified");
        return noStore(affordability.assess(owner,request));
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
    private static <T> ResponseEntity<T> noStore(T body){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
