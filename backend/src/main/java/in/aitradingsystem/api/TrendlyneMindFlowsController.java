package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlyneMindResearchFlows;
import in.aitradingsystem.provider.trendlyne.TrendlyneStockSnapshotService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Trendlyne research evidence inside Mind flows. Reads are local (no quota). Refresh
 * endpoints make at most the stated number of quota-reserved provider calls. Research
 * context only: nothing here places, sizes or prices an order.
 */
@RestController
public class TrendlyneMindFlowsController {
    private final String ownerSubject;
    private final TrendlyneMindResearchFlows flows;
    private final TrendlyneStockSnapshotService snapshots;
    private final in.aitradingsystem.provider.trendlyne.TrendlyneSmallCapSweep sweep;

    public TrendlyneMindFlowsController(@Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
            TrendlyneMindResearchFlows flows, TrendlyneStockSnapshotService snapshots,
            in.aitradingsystem.provider.trendlyne.TrendlyneSmallCapSweep sweep) {
        this.ownerSubject = ownerSubject; this.flows = flows; this.snapshots = snapshots; this.sweep = sweep;
    }

    public record StockRefresh(TrendlyneStockSnapshotService.RefreshResult metrics, String broker,
                               TrendlyneMindResearchFlows.Evidence evidence) {}

    // ---- Owner (app) ----
    @GetMapping("/api/customer/mind/v1/trendlyne/stocks/{symbol}")
    public ResponseEntity<TrendlyneMindResearchFlows.Evidence> stock(Authentication auth, @PathVariable String symbol) {
        requireOwner(auth);
        return ok(flows.evidence(code(symbol)));
    }

    /** Explicit owner refresh: at most 1 batch call (metrics) + 1 overview call (broker). */
    @PostMapping("/api/customer/mind/v1/trendlyne/stocks/{symbol}/refresh")
    public ResponseEntity<StockRefresh> refreshStock(Authentication auth, @PathVariable String symbol) {
        requireOwner(auth);
        return ok(doRefresh(code(symbol)));
    }

    @GetMapping("/api/customer/mind/v1/trendlyne/swing")
    public ResponseEntity<TrendlyneMindResearchFlows.SwingView> swing(Authentication auth) {
        requireOwner(auth);
        return ok(flows.swing());
    }

    @GetMapping("/api/customer/mind/v1/trendlyne/multibagger")
    public ResponseEntity<TrendlyneMindResearchFlows.MultibaggerView> multibagger(Authentication auth,
            @RequestParam(defaultValue = "50") int limit) {
        requireOwner(auth);
        return ok(flows.multibagger(Math.min(Math.max(limit, 1), 200)));
    }

    @GetMapping("/api/customer/mind/v1/trendlyne/portfolio")
    public ResponseEntity<TrendlyneMindResearchFlows.PortfolioView> portfolio(Authentication auth) {
        requireOwner(auth);
        return ok(flows.portfolio());
    }

    @GetMapping("/api/customer/mind/v1/trendlyne/trade-effects")
    public ResponseEntity<TrendlyneMindResearchFlows.TradeEffects> tradeEffects(Authentication auth) {
        requireOwner(auth);
        return ok(flows.tradeEffects(100));
    }

    // ---- Operator (API key) for verification ----
    @GetMapping("/api/admin/mind/trendlyne/stocks/{symbol}")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneMindResearchFlows.Evidence> adminStock(@PathVariable String symbol) {
        return ok(flows.evidence(code(symbol)));
    }

    @GetMapping("/api/admin/mind/trendlyne/portfolio")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneMindResearchFlows.PortfolioView> adminPortfolio() {
        return ok(flows.portfolio());
    }

    @GetMapping("/api/admin/mind/trendlyne/trade-effects")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneMindResearchFlows.TradeEffects> adminTradeEffects() {
        return ok(flows.tradeEffects(100));
    }

    @PostMapping("/api/admin/mind/trendlyne/stocks/{symbol}/refresh")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<StockRefresh> adminRefreshStock(@PathVariable String symbol) {
        return ok(doRefresh(code(symbol)));
    }

    @GetMapping("/api/admin/mind/trendlyne/swing")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneMindResearchFlows.SwingView> adminSwing() {
        return ok(flows.swing());
    }

    @GetMapping("/api/admin/mind/trendlyne/multibagger")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneMindResearchFlows.MultibaggerView> adminMultibagger(
            @RequestParam(defaultValue = "50") int limit) {
        return ok(flows.multibagger(Math.min(Math.max(limit, 1), 200)));
    }

    /** Micro/nano-cap fundamentals sweep (the evening job), capped at {@code calls} (≤40). */
    @PostMapping("/api/admin/mind/trendlyne/smallcap-sweep")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneStockSnapshotService.RefreshResult> adminSmallCapSweep(
            @RequestParam(defaultValue = "5") int calls) {
        return ok(sweep.sweep(Math.min(Math.max(calls, 1), 40)));
    }

    @GetMapping("/api/admin/mind/trendlyne/smallcap-coverage")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<in.aitradingsystem.provider.trendlyne.TrendlyneSmallCapSweep.Coverage> adminSmallCapCoverage() {
        return ok(sweep.coverage());
    }

    /** Same batched refresh the scheduler runs, capped at {@code maxCalls} (≤12). */
    @PostMapping("/api/admin/mind/trendlyne/refresh")
    @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public ResponseEntity<TrendlyneStockSnapshotService.RefreshResult> adminRefresh(
            @RequestParam(defaultValue = "3") int maxCalls) {
        return ok(flows.refresh(Math.min(Math.max(maxCalls, 1), 12), true));
    }

    private StockRefresh doRefresh(String code) {
        var metrics = snapshots.refreshMetrics(java.util.List.of(code), 1);
        String broker = snapshots.refreshBroker(code);
        return new StockRefresh(metrics, broker, flows.evidence(code));
    }

    private static String code(String symbol) {
        String c = TrendlyneStockSnapshotService.code(symbol);
        if (c == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid symbol");
        return c;
    }

    private void requireOwner(Authentication authentication) {
        if (ownerSubject.isBlank() || !(authentication instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner-only research");
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
