package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlynePersonalQuotaGateway;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal Mind operations metadata only. No provider data, credential or mutation. */
@RestController
public class MindTrendlyneStatusController {
    private final TrendlynePersonalQuotaGateway gateway;
    public MindTrendlyneStatusController(TrendlynePersonalQuotaGateway gateway) {
        this.gateway = gateway;
    }

    @GetMapping("/api/admin/mind/trendlyne/status")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlynePersonalQuotaGateway.Status> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.status());
    }
    /** Explicit internal operator request; not exposed by the customer edge. */
    @org.springframework.web.bind.annotation.PostMapping("/api/admin/mind/trendlyne/verify-connectivity")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlynePersonalQuotaGateway.Acceptance> verifyConnectivity() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.verifyConnectivity());
    }
}
