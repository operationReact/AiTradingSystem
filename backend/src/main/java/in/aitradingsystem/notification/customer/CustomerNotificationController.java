package in.aitradingsystem.notification.customer;

import in.aitradingsystem.user.CustomerIdentityStore;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/customer/notifications")
public class CustomerNotificationController {
    private final CustomerNotificationService service;
    private final CustomerIdentityStore identities;
    private final FcmPushTransport transport;
    public CustomerNotificationController(CustomerNotificationService service,CustomerIdentityStore identities,FcmPushTransport transport){this.service=service;this.identities=identities;this.transport=transport;}
    @GetMapping public ResponseEntity<CustomerNotificationService.Page> list(Authentication auth,@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="") String engine,@RequestParam(defaultValue="false") boolean unread,@RequestParam(defaultValue="0") int offset){return noStore(service.list(owner(auth),search,engine,unread,offset));}
    @GetMapping("/{id}") public ResponseEntity<CustomerNotificationService.Item> detail(Authentication auth,@PathVariable UUID id){return noStore(service.detail(owner(auth),id));}
    @PostMapping("/{id}/read") public ResponseEntity<Void> read(Authentication auth,@PathVariable UUID id){service.read(owner(auth),id);return ResponseEntity.noContent().build();}
    @PostMapping("/read-all") public ResponseEntity<Void> readAll(Authentication auth){service.readAll(owner(auth));return ResponseEntity.noContent().build();}
    @GetMapping("/delivery-status") public ResponseEntity<CustomerNotificationService.DeliveryStatus> delivery(Authentication auth){return noStore(service.deliveryStatus(owner(auth),transport.available()));}
    @GetMapping("/settings") public ResponseEntity<CustomerNotificationService.Settings> settings(Authentication auth){return noStore(service.settings(owner(auth)));}
    @PutMapping("/settings") public ResponseEntity<CustomerNotificationService.Settings> settings(Authentication auth,@RequestBody CustomerNotificationService.Settings s){return noStore(service.save(owner(auth),s));}
    public record Registration(String token,String platform){}
    @PostMapping("/devices") public ResponseEntity<CustomerNotificationService.Device> register(Authentication auth,@RequestBody Registration r){return noStore(service.register(owner(auth),r.token(),r.platform()));}
    @DeleteMapping("/devices/{id}") public ResponseEntity<Void> revoke(Authentication auth,@PathVariable UUID id){service.revoke(owner(auth),id);return ResponseEntity.noContent().build();}
    private UUID owner(Authentication auth){
        if(!(auth instanceof JwtAuthenticationToken jwt)||jwt.getToken().getIssuer()==null||auth.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject()).filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role())).map(CustomerIdentityStore.CustomerAccount::id).orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }
    private static <T> ResponseEntity<T> noStore(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
