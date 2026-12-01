package in.aitradingsystem.certification;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * P02-06 read API for the Implementation Control Center. Owner-only (exact Cognito subject), read-only,
 * research visibility. It exposes strategy eligibility and derived counts; it never authorizes a trade.
 */
@RestController
@RequestMapping("/api/customer/intraday/v1")
public final class IntradayStrategyEligibilityController {
    private final String ownerSubject;
    private final IntradayStrategyEligibilityService service;

    public IntradayStrategyEligibilityController(
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            IntradayStrategyEligibilityService service) {
        this.ownerSubject = ownerSubject;
        this.service = service;
    }

    public record StrategyEligibilityView(String strategyId, String name, String family,
            String assetClass, List<String> tradingHorizons, String intradayClassification,
            String implementationStatus, String dataReadiness, String evaluationStatus,
            String certificationStatus, String backtestResult, String oosResult, boolean paperReady,
            boolean liveReady, String blockingReasons, List<String> evidenceRefs) {}

    public record EligibilityReport(String schema,
            IntradayStrategyEligibilityService.EligibilitySummary summary,
            List<StrategyEligibilityView> strategies) {}

    @GetMapping("/strategy-eligibility")
    public ResponseEntity<EligibilityReport> eligibility(Authentication authentication) {
        if (ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner-only strategy eligibility");
        }
        var snapshot = service.snapshot();
        var views = snapshot.rows().stream().map(e -> new StrategyEligibilityView(
                e.strategyId(), e.name(), e.family(), e.assetClass(), e.tradingHorizons(),
                e.intradayClassification(), e.implementationStatus(), e.dataReadiness(),
                e.evaluationStatus(), e.effectiveCertificationStatus(snapshot.asOf()), e.backtestResult(), e.oosResult(),
                e.executableForPaper(snapshot.asOf()), e.executableForLive(snapshot.asOf()),
                e.blockingReasons(), e.evidenceRefs())).toList();
        var report = new EligibilityReport("minttick.intraday.eligibility.v1", snapshot.summary(), views);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(report);
    }
}
