package in.aitradingsystem.tradingrooms;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Never accepts a customer identifier or returns raw broker account data. */
@RestController
@RequestMapping("/api/operator/live-equity/owner-broker-evidence")
@PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
public class OwnerLiveEquityBrokerEvidenceController {
    private final OwnerLiveEquityBrokerEvidence evidence;

    public OwnerLiveEquityBrokerEvidenceController(OwnerLiveEquityBrokerEvidence evidence) {
        this.evidence=evidence;
    }

    @PostMapping
    public ResponseEntity<OwnerLiveEquityBrokerEvidence.Evidence> probe() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(evidence.probe());
    }
}
