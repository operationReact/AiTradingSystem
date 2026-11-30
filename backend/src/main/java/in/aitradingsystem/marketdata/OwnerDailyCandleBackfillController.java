package in.aitradingsystem.marketdata;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin/operator-only, bounded daily backfill through the server-side SSM-backed owner feed. */
@RestController
@Validated
@RequestMapping("/api/market-data/candles")
public class OwnerDailyCandleBackfillController {
    private final OwnerDailyCandleBackfillService service;

    public OwnerDailyCandleBackfillController(OwnerDailyCandleBackfillService service) {
        this.service = service;
    }

    public record Request(
            @Min(1) long instrumentId,
            @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {}

    /** Persists only validated provider candles; never submits or authorizes a trade. */
    @PostMapping("/owner-daily-backfills")
    @PreAuthorize("hasAnyRole('ADMIN', 'OPERATOR')")
    public CandleBackfillRun start(@Valid @RequestBody Request request) {
        return service.start(request.instrumentId(), request.fromDate(), request.toDate());
    }
}
