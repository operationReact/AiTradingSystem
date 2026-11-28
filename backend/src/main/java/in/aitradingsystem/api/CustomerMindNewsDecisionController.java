package in.aitradingsystem.api;

import in.aitradingsystem.mind.news.MindNewsDecision;
import in.aitradingsystem.mind.news.MindNewsArticleResolution;
import in.aitradingsystem.mind.news.MindNewsArticleResolutionService;
import in.aitradingsystem.mind.news.MindNewsDecisionService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only CUSTOMER surface connecting the News Analyzer to MintTick Mind.
 *
 * <p>Given an active instrument and a decision cutoff, Mind returns a deterministic conclusion from
 * already-analyzed, rights-checked news: impact, direction, confidence, freshness/conflict state and
 * the supporting evidence. Supplying {@code strategyDirection} asks "how does news inform a stock a
 * strategy already selected?"; omitting it asks "does news alone surface this stock, and in which
 * direction?". The existing {@code /api/customer/**} security rule requires ROLE_CUSTOMER.
 *
 * <p>This controller never invokes a model or an order path. The conclusion cannot place, size,
 * submit, retry or authorize an order in PAPER or LIVE.
 */
@RestController
@RequestMapping("/api/customer/mind/v1")
@Validated
public class CustomerMindNewsDecisionController {
    private final MindNewsDecisionService decisions;
    private final MindNewsArticleResolutionService resolutions;

    public CustomerMindNewsDecisionController(MindNewsDecisionService decisions,
            MindNewsArticleResolutionService resolutions) {
        this.decisions = decisions;
        this.resolutions = resolutions;
    }

    /**
     * News-first entry point: resolves a displayable article's analyzer symbols to canonical active
     * NSE cash-equity instruments and returns its timing. A missing or non-displayable article is 404,
     * so unapproved publisher content is not disclosed.
     */
    @GetMapping("/news-articles/{articleId}/resolution")
    public ResponseEntity<MindNewsArticleResolution> resolveArticle(@PathVariable UUID articleId) {
        MindNewsArticleResolution resolution = resolutions.resolve(articleId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "News article not found"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(resolution);
    }

    @GetMapping("/news-decision")
    public ResponseEntity<MindNewsDecision> decide(
            @RequestParam @Min(1) long instrumentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant asOf,
            @RequestParam(required = false) @Min(-1) @Max(1) Integer strategyDirection) {
        if (asOf.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Future decision cutoffs are not supported");
        }
        MindNewsDecision decision = decisions.decide(instrumentId, asOf, strategyDirection);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(decision);
    }
}
