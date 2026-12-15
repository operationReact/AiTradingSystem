package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlynePersonalQuotaGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Owner-scoped metadata and fixed quota-reserved diagnostic, never raw data or credentials. */
@RestController
public final class OwnerTrendlyneStatusController {
    private final String ownerSubject;
    private final TrendlynePersonalQuotaGateway gateway;
    public OwnerTrendlyneStatusController(@Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            TrendlynePersonalQuotaGateway gateway) {
        this.ownerSubject = ownerSubject;
        this.gateway = gateway;
    }

    @GetMapping("/api/customer/mind/v1/owner-trendlyne-status")
    public ResponseEntity<TrendlynePersonalQuotaGateway.Status> status(Authentication authentication) {
        requireOwner(authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.status());
    }

    @PostMapping("/api/customer/mind/v1/owner-trendlyne-verify")
    public ResponseEntity<TrendlynePersonalQuotaGateway.Acceptance> verify(Authentication authentication) {
        requireOwner(authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.verifyConnectivity());
    }

    private void requireOwner(Authentication authentication) {
        if (ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner-only research status");
    }
}
