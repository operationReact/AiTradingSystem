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

/** Internal admin-only personal research; never add to the public customer edge. */
@RestController
public class TrendlyneMindResearchController {
    private final MindLiveRuntime runtime;
    private final TrendlyneMindResearchService service;
    private final TrendlyneVerifiedEnrichmentWorker worker;

    public TrendlyneMindResearchController(MindLiveRuntime runtime, TrendlyneMindResearchService service,
            TrendlyneVerifiedEnrichmentWorker worker) {
        this.runtime=runtime;this.worker=worker;
        this.service=service;
    }

    @org.springframework.web.bind.annotation.GetMapping("/api/admin/mind/research-enrichment/trendlyne-status")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlyneVerifiedEnrichmentWorker.Status> status(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(worker.status());
    }

    public record Request(int limit, Map<Long,String> resolvedCodes, List<String> parameters) {}

    @PostMapping("/api/admin/mind/research-enrichment/trendlyne-execute")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlyneMindResearchService.Receipt> execute(@RequestBody Request request) {
        if (request == null || request.limit() < 1 || request.limit() > 200)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid research request");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                service.research(runtime.enrichmentPriority(request.limit()),
                    request.resolvedCodes(),request.parameters()));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid research request");
        }
    }
}
