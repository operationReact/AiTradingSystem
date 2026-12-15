package in.aitradingsystem.provider.trendlyne;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Internal personal research only, not a customer edge or trading endpoint. */
@RestController
public final class TrendlyneCategoryResearchController {
    private final TrendlyneCategoryResearchService service;
    public TrendlyneCategoryResearchController(TrendlyneCategoryResearchService service) {
        this.service=service;
    }
    public record Request(TrendlyneCategoryResearchService.Category category,String subject) {}
    @PostMapping("/api/admin/mind/research-enrichment/trendlyne-category")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TrendlyneCategoryResearchService.Receipt> execute(@RequestBody Request request) {
        if(request==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid category request");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.research(request.category(),request.subject()));
        } catch(IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid category request");
        }
    }
}
