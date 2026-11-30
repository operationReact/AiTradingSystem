package in.aitradingsystem.marketdata;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * P01-05: owner-only, PostgreSQL-backed intraday historical coverage. Exposes the derived coverage
 * ledger (expected vs present vs missing per instrument/session/interval, eligibility, failures, retry
 * state, freshness and a deterministic snapshot id) for the Implementation Control Center drilldown.
 *
 * <p>Read-only and owner-scoped by exact Cognito subject, exactly like the other owner-history routes.
 * Like them it is served on the owner deployment, not the account-only public edge.
 */
@RestController
@RequestMapping("/api/customer/owner-history/v1")
public final class IntradayCoverageController {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int DEFAULT_LOOKBACK_DAYS = 90;
    private static final int MAX_RANGE_DAYS = 366;

    private final String ownerSubject;
    private final IntradayCoverageService coverage;
    private final Clock clock;

    public IntradayCoverageController(@Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            IntradayCoverageService coverage, Clock clock) {
        this.ownerSubject = ownerSubject;
        this.coverage = coverage;
        this.clock = clock;
    }

    @GetMapping("/intraday-coverage")
    public ResponseEntity<IntradayCoverageService.CoverageReport> coverage(
            Authentication authentication,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {
        if (ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner-only coverage");
        }
        LocalDate today = LocalDate.now(clock.withZone(IST));
        LocalDate to = toDate == null ? today.minusDays(1) : toDate;
        LocalDate from = fromDate == null ? to.minusDays(DEFAULT_LOOKBACK_DAYS) : fromDate;
        if (to.isAfter(today) || from.isAfter(to)
                || ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid coverage range");
        }
        var report = coverage.ownerCoverage(ownerSubject, from, to, clock.instant());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(report);
    }
}
