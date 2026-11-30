package in.aitradingsystem.certification;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Private operator certification-decision ingress (P00-03 approval mechanism). This is the ONLY path
 * that may set a strategy CERTIFIED and enable paper/live readiness. It requires an authenticated
 * ADMIN/OPERATOR role and must never be exposed through the public account edge. The orchestrator and
 * the automated agent never call it — certification is a deliberate human decision against an approved
 * policy version. No real-money dispatch is authorized by certifying.
 */
@RestController
@PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
@RequestMapping("/api/operator/intraday-certification")
public class OperatorCertificationDecisionController {
    private final IntradayStrategyEligibilityService service;

    public OperatorCertificationDecisionController(IntradayStrategyEligibilityService service) {
        this.service = service;
    }

    public record DecisionRequest(String certificationStatus, String policyVersion, boolean paperReady,
            boolean liveReady, String blockingReasons) {}

    @PostMapping("/strategies/{strategyId}/decision")
    public ResponseEntity<Void> decide(@PathVariable String strategyId,
            @RequestBody DecisionRequest request, Authentication authentication) {
        String decidedBy = authentication == null ? "operator" : authentication.getName();
        service.recordCertificationDecision(strategyId, request.certificationStatus(),
                request.policyVersion(), request.paperReady(), request.liveReady(), decidedBy,
                request.blockingReasons());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).build();
    }
}
