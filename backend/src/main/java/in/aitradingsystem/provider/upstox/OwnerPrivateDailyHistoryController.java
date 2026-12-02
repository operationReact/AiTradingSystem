package in.aitradingsystem.provider.upstox;

import java.time.LocalDate;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only, bounded ingestion of Upstox daily candles into the private research archive. */
@RestController
@Validated
@RequestMapping("/api/customer/owner-research/v1")
public final class OwnerPrivateDailyHistoryController {
    private final OwnerPrivateDailyHistoryService service;

    public OwnerPrivateDailyHistoryController(OwnerPrivateDailyHistoryService service) {
        this.service = service;
    }

    public record Request(long instrumentId, LocalDate fromDate, LocalDate throughDate) {}
    public record Failure(String code) {}

    @PostMapping("/daily-history")
    public ResponseEntity<?> acquire(Authentication authentication, @RequestBody Request request) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))
                || !service.authorizes(jwt.getToken().getSubject())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                    .body(new Failure("OWNER_NOT_AUTHORIZED"));
        }
        if (request == null) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(new Failure("INVALID_HISTORY_WINDOW"));
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(service.acquire(jwt.getToken().getSubject(), request.instrumentId(),
                            request.fromDate(), request.throughDate()));
        } catch (OwnerPrivateDailyHistoryService.DailyHistoryException failure) {
            HttpStatus status = switch (failure.code()) {
                case "INVALID_HISTORY_WINDOW" -> HttpStatus.BAD_REQUEST;
                case "INSTRUMENT_UNAVAILABLE" -> HttpStatus.NOT_FOUND;
                case "HISTORY_WINDOW_ALREADY_RUNNING" -> HttpStatus.CONFLICT;
                default -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                    .body(new Failure(failure.code()));
        }
    }
}
