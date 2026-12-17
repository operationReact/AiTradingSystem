package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService;
import in.aitradingsystem.provider.trendlyne.TrendlynePersonalQuotaGateway;
import java.util.Set;
import org.springframework.web.bind.annotation.RequestBody;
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
    private final TrendlyneCategoryResearchService research;
    /** Stock research views the owner may request from the app; quota and cache stay in the service. */
    static final Set<TrendlyneCategoryResearchService.Category> OWNER_CATEGORIES = Set.of(
        TrendlyneCategoryResearchService.Category.ENTITY_SEARCH,
        TrendlyneCategoryResearchService.Category.OVERVIEW,
        TrendlyneCategoryResearchService.Category.TECHNICAL,
        TrendlyneCategoryResearchService.Category.NEWS,
        TrendlyneCategoryResearchService.Category.EVENTS,
        TrendlyneCategoryResearchService.Category.SHAREHOLDING,
        TrendlyneCategoryResearchService.Category.INSIDER,
        TrendlyneCategoryResearchService.Category.BULK_BLOCK,
        TrendlyneCategoryResearchService.Category.DOCUMENTS);
    public record ResearchRequest(TrendlyneCategoryResearchService.Category category, String subject) {}
    public OwnerTrendlyneStatusController(@Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            TrendlynePersonalQuotaGateway gateway, TrendlyneCategoryResearchService research) {
        this.ownerSubject = ownerSubject;
        this.gateway = gateway;
        this.research = research;
    }

    /** Owner-only stock research (overview, technicals, news, events, holdings, documents). */
    @PostMapping("/api/customer/mind/v1/owner-trendlyne-research")
    public ResponseEntity<TrendlyneCategoryResearchService.Receipt> research(Authentication authentication,
            @RequestBody ResearchRequest request) {
        requireOwner(authentication);
        if (request == null || request.category() == null || !OWNER_CATEGORIES.contains(request.category())
                || request.subject() == null || !request.subject().strip().matches("[A-Za-z0-9&.\\- ]{1,40}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid research request");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(research.researchForOwner(request.category(), request.subject().strip()));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid research request");
        }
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
