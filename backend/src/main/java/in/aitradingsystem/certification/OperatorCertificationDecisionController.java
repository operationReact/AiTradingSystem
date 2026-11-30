package in.aitradingsystem.certification;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Private operator certification-decision ingress (P00-03 approval mechanism). The ONLY path that may
 * set a strategy CERTIFIED. Requires ADMIN/OPERATOR and must never be exposed through the public account
 * edge.
 *
 * <p>An authenticated operator is NOT sufficient on its own: {@link CertificationDecisionGate} refuses
 * CERTIFIED unless an APPROVED policy with recorded thresholds exists, a completed evaluation with
 * backtest and out-of-sample PASS evidence and a reproducible reference is present, the policy version
 * matches, data is READY, an expiry within policy maximum is given, and a rationale is recorded. Refused
 * decisions write nothing. A certification decision never grants live permission.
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
            boolean liveReady, Instant expiresAt, String rationale) {}

    @PostMapping("/strategies/{strategyId}/decision")
    public ResponseEntity<Map<String, Object>> decide(@PathVariable String strategyId,
            @RequestBody DecisionRequest request, Authentication authentication) {
        String decidedBy = authentication == null ? "unknown-operator" : authentication.getName();
        service.recordCertificationDecision(strategyId, request.certificationStatus(),
                request.policyVersion(), request.paperReady(), request.liveReady(), decidedBy,
                request.expiresAt(), request.rationale());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("strategyId", strategyId, "certificationStatus", request.certificationStatus(),
                        "liveGranted", false));
    }

    /** Refused decisions return the complete list of missing evidence; nothing was written. */
    @ExceptionHandler(IntradayStrategyEligibilityService.CertificationDecisionRefusedException.class)
    public ResponseEntity<Map<String, Object>> refused(
            IntradayStrategyEligibilityService.CertificationDecisionRefusedException e) {
        List<String> reasons = e.reasons();
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                .body(Map.of("status", "REFUSED", "blockingReasons", reasons));
    }
}
