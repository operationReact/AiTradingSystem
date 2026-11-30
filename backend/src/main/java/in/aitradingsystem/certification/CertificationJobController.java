package in.aitradingsystem.certification;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * P02-03 owner-only certification-job API. Creating or processing a job runs offline backtests only;
 * it never places an order. Owner-scoped by exact Cognito subject.
 */
@RestController
@RequestMapping("/api/customer/intraday/v1")
public final class CertificationJobController {
    private final String ownerSubject;
    private final CertificationJobService jobs;

    public CertificationJobController(@Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            CertificationJobService jobs) {
        this.ownerSubject = ownerSubject;
        this.jobs = jobs;
    }

    public record CreateJobRequest(String idempotencyKey, String policyVersion, String dataset,
            String interval, long instrumentId, LocalDate fromDate, LocalDate toDate, int maxConcurrency,
            List<CertificationJobService.StrategyRef> strategies) {}

    private void requireOwner(Authentication authentication) {
        if (ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner-only certification jobs");
        }
    }

    @PostMapping("/certification-jobs")
    public ResponseEntity<CertificationJobService.JobView> create(Authentication authentication,
            @RequestBody CreateJobRequest request) {
        requireOwner(authentication);
        if (request == null || request.strategies() == null || request.strategies().isEmpty()
                || request.fromDate() == null || request.toDate() == null
                || request.toDate().isBefore(request.fromDate()) || request.instrumentId() < 1
                || request.dataset() == null || request.interval() == null
                || request.policyVersion() == null || request.policyVersion().isBlank()
                || request.strategies().size() > 300) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid certification job request");
        }
        UUID id = jobs.createJob(request.idempotencyKey(), request.policyVersion(), request.dataset(),
                request.interval(), request.instrumentId(), request.fromDate(), request.toDate(),
                request.maxConcurrency() < 1 ? 1 : request.maxConcurrency(), request.strategies());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore())
                .body(jobs.getJob(id));
    }

    @PostMapping("/certification-jobs/{id}/process")
    public ResponseEntity<CertificationJobService.JobView> process(Authentication authentication,
            @PathVariable UUID id) {
        requireOwner(authentication);
        if (jobs.getJob(id) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such job");
        jobs.processPending(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.getJob(id));
    }

    @PostMapping("/certification-jobs/{id}/cancel")
    public ResponseEntity<CertificationJobService.JobView> cancel(Authentication authentication,
            @PathVariable UUID id) {
        requireOwner(authentication);
        if (jobs.getJob(id) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such job");
        jobs.cancel(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.getJob(id));
    }

    @GetMapping("/certification-jobs/{id}")
    public ResponseEntity<CertificationJobService.JobView> get(Authentication authentication,
            @PathVariable UUID id) {
        requireOwner(authentication);
        var view = jobs.getJob(id);
        if (view == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such job");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
