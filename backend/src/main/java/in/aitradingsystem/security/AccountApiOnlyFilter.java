package in.aitradingsystem.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Public-edge isolation for the dedicated customer account deployment.
 * This does not rely on endpoint annotations or roles: unrelated trading
 * handlers, OpenAPI docs and operational endpoints never reach Spring MVC.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "minttick.account-api-only.enabled", havingValue = "true")
public final class AccountApiOnlyFilter extends OncePerRequestFilter {
    private static final Set<String> AUTH_PATHS = Set.of(
        "/api/auth/cognito/provision",
        "/api/auth/cognito/me"
    );
    private static final Set<String> CUSTOMER_ROOM_COLLECTION = Set.of("/api/customer/trading-rooms");
    private static final Set<String> BROKER_READS = Set.of(
        "/api/customer/brokers/angel-one/status",
        "/api/customer/brokers/angel-one/diagnostics",
        "/api/customer/brokers/angel-one/configured-login",
        "/api/customer/brokers/angel-one/funds",
        "/api/customer/brokers/angel-one/holdings",
        "/api/customer/brokers/angel-one/positions",
        "/api/customer/brokers/angel-one/orders");
    private static final Set<String> CUSTOMER_MARKET_READS = Set.of(
        "/api/customer/market-data/instruments",
        "/api/customer/market-data/instruments/status",
        "/api/customer/market-data/quotes",
        "/api/customer/market-data/snapshot",
        "/api/customer/market-data/candles",
        "/api/customer/market-data/quotes/detail",
        "/api/customer/market-data/overview",
        "/api/customer/market-data/universe-facets",
        "/api/customer/market-data/full-quote-coverage",
        "/api/customer/market-data/board",
        "/api/customer/market-data/board/summary");
    // Owner identity is checked independently by the private history controllers.
    private static final Set<String> OWNER_INTRADAY_READS = Set.of(
        "/api/customer/owner-history/v1/intraday-candles",
        "/api/customer/owner-history/v1/intraday-coverage");
    private static final Set<String> PORTFOLIO_READS = Set.of(
        "/api/customer/portfolio/records",
        "/api/customer/home/v1/summary",
        "/api/customer/home/v1/activity");
    private static final String PORTFOLIO_HISTORY = "/api/customer/portfolio/history";
    private static final String CUSTOMER_WATCHLIST = "/api/customer/watchlist";
    private static final java.util.regex.Pattern CUSTOMER_WATCHLIST_ITEM =
        java.util.regex.Pattern.compile("^/api/customer/watchlist/items/[0-9]{1,18}$");
    private static final Set<String> UPSTOX_READS = Set.of(
        "/api/customer/brokers/upstox/status",
        "/api/customer/brokers/upstox/configured-login",
        "/api/customer/brokers/upstox/funds",
        "/api/customer/brokers/upstox/holdings",
        "/api/customer/brokers/upstox/positions",
        "/api/customer/brokers/upstox/orders",
        "/api/customer/brokers/upstox/registered-ips");
    private static final Set<String> UPSTOX_WRITES = Set.of(
        "/api/customer/brokers/upstox/start",
        "/api/customer/brokers/upstox/connect-configured",
        "/api/customer/brokers/upstox/disconnect");
    private static final String UPSTOX_CALLBACK = "/api/customer/brokers/upstox/callback";
    private static final Set<String> BROKER_WRITES = Set.of(
        "/api/customer/brokers/angel-one/connect",
        "/api/customer/brokers/angel-one/connect-configured",
        "/api/customer/brokers/angel-one/disconnect");
    private static final java.util.regex.Pattern CUSTOMER_ROOM_DETAIL =
        java.util.regex.Pattern.compile("^/api/customer/trading-rooms/[0-9a-fA-F-]{36}$");
    private static final java.util.regex.Pattern CUSTOMER_ROOM_SESSIONS =
        java.util.regex.Pattern.compile("^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/sessions$");
    private static final java.util.regex.Pattern CUSTOMER_ROOM_THESIS =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/thesis$");

    private static final java.util.regex.Pattern PAPER_WALLET_RESOURCE =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/paper/(activate|account|ledger|resume|pause|orders|positions)$");

    /** Explicit customer PAPER-only long-option route. Never LIVE or admin. */
    private static final java.util.regex.Pattern PAPER_FNO_RESOURCE =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/paper/fno/(orders|positions|market|expiries|reconciliation|wallet-reconciliation)$");

    private static final java.util.regex.Pattern CUSTOMER_EXECUTION_RESOURCE =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/(execution/readiness|orders/preflight|live/equity/capability|live/equity/orders|live/equity/orders/[0-9a-fA-F-]{36}/reconcile)$");

    private static final java.util.regex.Pattern CUSTOMER_INTENT_RESOURCE =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/orders/intents$");

    /** Mintick Mind progress registry: read-only status plus owner notes (no status writes). */
    /** Advisory, read-only order affordability (POST computes; nothing is placed or modified). */
    private static final String ORDER_AFFORDABILITY = "/api/customer/order-affordability";
    private static final String MIND_PROGRESS = "/api/customer/mind/v1/progress";
    private static final String MIND_PROGRESS_INVENTORY = "/api/customer/mind/v1/progress/inventory";
    private static final String MIND_PAPER_PORTFOLIO = "/api/customer/mind/v1/paper-portfolio";
    private static final String MIND_PAPER_JOURNAL = "/api/customer/mind/v1/paper-journal";
    private static final String MIND_ASSISTANT_QUERY = "/api/customer/mind/v1/assistant/query";
    private static final String MIND_RESEARCH_ENGINES = "/api/customer/mind/v1/research-engines";
    /** Existing customer-authenticated, read-only Mind research endpoints used by the Flutter app. */
    private static final Set<String> MIND_RESEARCH_READS = Set.of(
        "/api/customer/mind/v1/delivery-progress",
        "/api/customer/mind/v1/overview",
        "/api/customer/mind/v1/live-processing",
        "/api/customer/mind/v1/live-processing/stocks",
        "/api/customer/mind/v1/paper-runtime-evidence",
        "/api/customer/mind/v1/research-runtime-evidence",
        "/api/customer/mind/v1/analysis",
        "/api/customer/mind/v1/analysis/decisions",
        "/api/customer/mind/v1/analysis/overview",
        "/api/customer/mind/v1/analysis/ideas",
        "/api/customer/mind/v1/home",
        "/api/customer/mind/v1/analysis/overview/recheck",
        "/api/customer/mind/v1/analysis/intelligence",
        "/api/customer/mind/v1/adaptive-outcomes",
        "/api/customer/mind/v1/live-decisions",
        "/api/customer/mind/v1/owner-trendlyne-status",
        "/api/customer/mind/v1/fno-evaluation",
        "/api/customer/mind/v1/evidence",
        "/api/customer/mind/v1/strategy-replay",
        "/api/customer/mind/v1/decision-history",
        "/api/customer/mind/v1/verified-news-evidence",
        "/api/customer/mind/v1/decision-outcomes",
        "/api/customer/mind/v1/ma-walkforward",
        "/api/customer/mind/v1/prospective-cohort",
        "/api/customer/mind/v1/prospective-signals",
        "/api/customer/mind/v1/prospective-outcomes",
        "/api/customer/mind/v1/prospective-evidence-completeness");
    private static final java.util.regex.Pattern MIND_PROGRESS_ITEM =
        java.util.regex.Pattern.compile(
            "^/api/customer/mind/v1/progress/items/[a-z]+\\.[A-Za-z0-9._-]{1,90}(/notes)?$");

    /** Owner-initiated Mind strategy cycle in a funded PAPER room (POST run, GET history). */
    private static final java.util.regex.Pattern MIND_PAPER_CYCLES =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/mind/paper-cycles$");
    /** Separate owner-triggered one-tick virtual F&O strategy cycle: POST only. */
    private static final java.util.regex.Pattern MIND_FNO_PAPER_CYCLES =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/mind/fno/paper-cycles$");
    private static final java.util.regex.Pattern MIND_FNO_PAPER_AUTOMATION =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/mind/fno/paper-automation(/control|/entry-pause|/history|/performance|/strategy-analytics|/open-baskets|/opportunity-audit|/position-events/[0-9a-fA-F-]{36})?$");
    private static final java.util.regex.Pattern MIND_FNO_LIVE_PROPOSAL =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/mind/fno/live-proposal$");
    /** Exact, room-scoped LIVE F&O surface; JWT and per-order confirmation
     * are independently enforced by API Gateway and the order controller. */
    private static final java.util.regex.Pattern OWNER_LIVE_FNO =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/live/fno/(capability|expiries|market|orders)$");
    private static final java.util.regex.Pattern OWNER_LIVE_FNO_RECONCILE =
        java.util.regex.Pattern.compile(
            "^/api/customer/trading-rooms/[0-9a-fA-F-]{36}/live/fno/orders/[0-9a-fA-F-]{36}/reconcile$");

    private static final Set<String> HEALTH_PATHS = Set.of(
        "/actuator/health",
        "/actuator/health/readiness",
        "/actuator/health/liveness"
    );

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        String prefix = request.getContextPath();
        String path = uri.startsWith(prefix) ? uri.substring(prefix.length()) : "";
        String method = request.getMethod();
        boolean allowed = (AUTH_PATHS.contains(path)
                && ("GET".equals(method) || "POST".equals(method) || "OPTIONS".equals(method))
                && ("/api/auth/cognito/me".equals(path) ? !"POST".equals(method) : !"GET".equals(method)))
            || (HEALTH_PATHS.contains(path) && "GET".equals(method))
            || (CUSTOMER_ROOM_COLLECTION.contains(path)
                && Set.of("GET", "POST", "OPTIONS").contains(method))
            || (CUSTOMER_WATCHLIST.equals(path)
                && Set.of("GET", "POST", "OPTIONS").contains(method))
            || (CUSTOMER_WATCHLIST_ITEM.matcher(path).matches()
                && Set.of("DELETE", "OPTIONS").contains(method))
            || (CUSTOMER_ROOM_DETAIL.matcher(path).matches()
                && Set.of("GET", "DELETE", "OPTIONS").contains(method))
            || (CUSTOMER_ROOM_SESSIONS.matcher(path).matches()
                && Set.of("GET", "OPTIONS").contains(method))
            || (CUSTOMER_ROOM_THESIS.matcher(path).matches()
                && Set.of("GET", "PUT", "OPTIONS").contains(method))
            || (BROKER_READS.contains(path)
                && Set.of("GET", "OPTIONS").contains(method))
            || (PORTFOLIO_HISTORY.equals(path)
                && Set.of("GET", "POST", "OPTIONS").contains(method))
            || (PORTFOLIO_READS.contains(path)
                && Set.of("GET", "OPTIONS").contains(method))
            || (CUSTOMER_MARKET_READS.contains(path)
                && Set.of("GET", "OPTIONS").contains(method))
            || (OWNER_INTRADAY_READS.contains(path)
                && Set.of("GET", "OPTIONS").contains(method))
            || (BROKER_WRITES.contains(path)
                && Set.of("POST", "OPTIONS").contains(method))
            || (UPSTOX_READS.contains(path) && Set.of("GET", "OPTIONS").contains(method))
            || (UPSTOX_WRITES.contains(path) && Set.of("POST", "OPTIONS").contains(method))
            || (UPSTOX_CALLBACK.equals(path) && "GET".equals(method))
            || (PAPER_WALLET_RESOURCE.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || ((path.endsWith("/activate") || path.endsWith("/resume")
                        || path.endsWith("/pause")) && "POST".equals(method))
                    || (path.endsWith("/orders")
                        && ("GET".equals(method) || "POST".equals(method)))
                    || ((path.endsWith("/account") || path.endsWith("/ledger")
                        || path.endsWith("/positions")) && "GET".equals(method))))
            || (PAPER_FNO_RESOURCE.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || (path.endsWith("/orders")
                        && ("GET".equals(method) || "POST".equals(method)))
                    || (path.endsWith("/positions") && "GET".equals(method))
                    || (path.endsWith("/market") && "GET".equals(method))
                    || (path.endsWith("/expiries") && "GET".equals(method))
                    || (path.endsWith("/reconciliation") && "GET".equals(method))
                    || (path.endsWith("/wallet-reconciliation") && "GET".equals(method))))
            || (CUSTOMER_EXECUTION_RESOURCE.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || (path.endsWith("/execution/readiness") && "GET".equals(method))
                    || (path.endsWith("/live/equity/capability") && "GET".equals(method))
                    || (path.endsWith("/live/equity/orders") && Set.of("GET", "POST").contains(method))
                    || (path.endsWith("/reconcile") && "POST".equals(method))
                    || (path.endsWith("/orders/preflight") && "POST".equals(method))))
            || (CUSTOMER_INTENT_RESOURCE.matcher(path).matches()
                && Set.of("GET", "POST", "OPTIONS").contains(method))
            || (MIND_PAPER_CYCLES.matcher(path).matches()
                && Set.of("GET", "POST", "OPTIONS").contains(method))
            || (MIND_FNO_PAPER_CYCLES.matcher(path).matches()
                && Set.of("POST", "OPTIONS").contains(method))
            || (MIND_FNO_PAPER_AUTOMATION.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || ("POST".equals(method)&&(path.endsWith("/control")||path.endsWith("/entry-pause")))
                    || ("GET".equals(method)&&!path.endsWith("/control")&&!path.endsWith("/entry-pause"))))
            || (MIND_FNO_LIVE_PROPOSAL.matcher(path).matches()
                && Set.of("GET","OPTIONS").contains(method))
            || (OWNER_LIVE_FNO.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || ("GET".equals(method))
                    || ("POST".equals(method)&&path.endsWith("/orders"))))
            || (OWNER_LIVE_FNO_RECONCILE.matcher(path).matches()
                && Set.of("POST","OPTIONS").contains(method))
            || (MIND_PROGRESS.equals(path) && Set.of("GET", "OPTIONS").contains(method))
            || (MIND_PROGRESS_INVENTORY.equals(path) && Set.of("GET", "OPTIONS").contains(method))
            || (MIND_PAPER_PORTFOLIO.equals(path) && Set.of("GET", "OPTIONS").contains(method))
            || (MIND_PAPER_JOURNAL.equals(path) && Set.of("GET", "OPTIONS").contains(method))
            || ("/api/customer/mind/v1/owner-trendlyne-verify".equals(path) && Set.of("POST", "OPTIONS").contains(method))
            || ("/api/customer/mind/v1/owner-trendlyne-research".equals(path) && Set.of("POST", "OPTIONS").contains(method))
            || (Set.of("GET", "OPTIONS").contains(method) && path.matches("^/api/customer/mind/v1/trendlyne/(swing|multibagger|trade-effects|portfolio|stocks/[A-Za-z0-9_.&-]{1,64})$"))
            || (Set.of("POST", "OPTIONS").contains(method) && path.matches("^/api/customer/mind/v1/trendlyne/stocks/[A-Za-z0-9_.&-]{1,64}/refresh$"))
            || (MIND_RESEARCH_READS.contains(path) && Set.of("GET", "OPTIONS").contains(method))
            || (Set.of("GET", "OPTIONS").contains(method) && path.matches("^/api/customer/mind/v1/live-processing/stocks/[1-9][0-9]{0,17}$"))
            || (Set.of("GET", "OPTIONS").contains(method) && path.matches("^/api/customer/mind/v1/live-decisions/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/qualification$"))
            || ("/api/customer/mind/v1/broker-preference".equals(path) && Set.of("GET","POST","OPTIONS").contains(method))
            || ("/api/customer/mind/v1/broker-context".equals(path) && Set.of("GET","OPTIONS").contains(method))
            || ("/api/customer/mind/v1/execution-routing".equals(path) && Set.of("GET","OPTIONS").contains(method))
            || (MIND_ASSISTANT_QUERY.equals(path) && Set.of("POST", "OPTIONS").contains(method))
            || (MIND_RESEARCH_ENGINES.equals(path) && Set.of("GET", "OPTIONS").contains(method))
            || (ORDER_AFFORDABILITY.equals(path) && Set.of("POST", "OPTIONS").contains(method))
            || (MIND_PROGRESS_ITEM.matcher(path).matches()
                && ("OPTIONS".equals(method)
                    || (path.endsWith("/notes") ? "POST".equals(method) : "GET".equals(method))));
        if (!allowed) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }
}
