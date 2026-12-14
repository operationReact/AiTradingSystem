package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.scanner.MindLiveRuntime;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Operator preview only. Never calls a provider or exposes private provider data. */
@RestController
public final class TrendlyneMindEnrichmentController {
    private final MindLiveRuntime runtime;
    public TrendlyneMindEnrichmentController(MindLiveRuntime runtime) { this.runtime=runtime; }

    public record Request(int limit, Map<Long,String> resolvedCodes, List<String> parameters,
            List<TrendlyneMindEnrichmentPlan.FreshMetric> freshness,
            TrendlyneRequestPlanner.Budget budget) {}

    @PostMapping("/api/admin/mind/research-enrichment/trendlyne-preview")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlyneMindEnrichmentPlan.Preview> preview(@RequestBody Request request) {
        if (request == null || request.limit() < 1 || request.limit() > 200)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid enrichment preview");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                TrendlyneMindEnrichmentPlan.preview(runtime.enrichmentPriority(request.limit()),
                    request.resolvedCodes(),request.parameters(),request.freshness(),request.budget()));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid enrichment preview");
        }
    }
}
