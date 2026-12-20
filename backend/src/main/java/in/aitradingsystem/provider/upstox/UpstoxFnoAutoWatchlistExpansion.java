package in.aitradingsystem.provider.upstox;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.tradingrooms.FnoFuturesContractRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Optional additive-only, source-proven watchlist expansion into the EXISTING
 * one-account Upstox V3 socket. The initial 64-key NIFTY stream starts through
 * its own existing AUTO policy; this service adds fairly bounded near/far
 * expiry rounds without starting/stopping/rotating an active socket.
 *
 * This is a bridge for approved watchlist underlyings, not a surrogate for
 * Mintick Mind's original independently validated model scores or positions.
 * Disabled by default. Requires independent explicit operator configuration,
 * verified BOD/catalog and display rights. Never places broker orders.
 */
@Service
@ConditionalOnProperty(name = {
    "minttick.upstox-fno.v3-feed-enabled",
    "minttick.upstox-fno.auto-market-feed-enabled",
    "minttick.upstox-fno.auto-expand-watchlist-enabled"
}, havingValue = "true")
public final class UpstoxFnoAutoWatchlistExpansion {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Duration COOLDOWN = Duration.ofMinutes(1);
    private static final Duration FAILURE_BACKOFF = Duration.ofMinutes(3);
    private final UpstoxAnalyticsSource source;
    private final FnoFuturesContractRegistry catalog;
    private final UpstoxFnoV3LiveFeedService feed;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean displayRights;
    private final List<String> configured;
    private final boolean configValid;
    private int nextTarget;
    private final Map<String,Integer> expiryCursor=new HashMap<>();
    private Instant nextAttempt = Instant.EPOCH;
    private String lastState = "WAITING_FOR_CONNECTED_SOCKET";

    public record State(String state, int configuredUnderlyings,
            int nextUnderlyingIndex, Instant nextAttemptAt,
            boolean liveTradingEnabled) {}

    @Autowired
    public UpstoxFnoAutoWatchlistExpansion(
            UpstoxAnalyticsSource source,
            FnoFuturesContractRegistry catalog,
            UpstoxFnoV3LiveFeedService feed,
            MarketSessionCalendar calendar,
            @Value("${minttick.upstox-fno.display-rights-verified:false}")
            boolean displayRights,
            @Value("${minttick.upstox-fno.auto-expand-underlyings:}")
            String targetKeys) {
        this(source, catalog, feed, calendar, Clock.systemUTC(),
            displayRights, targetKeys);
    }

    UpstoxFnoAutoWatchlistExpansion(UpstoxAnalyticsSource source,
            FnoFuturesContractRegistry catalog,
            UpstoxFnoV3LiveFeedService feed,
            MarketSessionCalendar calendar, Clock clock,
            boolean displayRights, String targetKeys) {
        this.source = source;
        this.catalog = catalog;
        this.feed = feed;
        this.calendar = calendar;
        this.clock = clock;
        this.displayRights = displayRights;
        List<String> cleaned = new ArrayList<>();
        boolean valid = targetKeys != null && !targetKeys.isBlank();
        if (valid) {
            var seen = new HashSet<String>();
            String[] targets = targetKeys.split(";", -1);
            valid = targets.length <= 8;
            for (String raw : targets) {
                String key = raw.strip();
                if (!key.matches(
                        "(?:NSE_EQ\\|[A-Za-z0-9._-]{1,64}|NSE_INDEX\\|[A-Za-z0-9 ._-]{1,64})") ||
                        !seen.add(key)) {
                    valid = false;
                }
                cleaned.add(key);
            }
        }
        this.configValid = valid;
        this.configured = valid ? List.copyOf(cleaned) : List.of();
    }

    public synchronized State status() {
        return new State(lastState, configured.size(), nextTarget,
            nextAttempt, false);
    }

    @Scheduled(
        fixedDelayString = "${minttick.upstox-fno.auto-expand-check-ms:60000}",
        initialDelayString = "${minttick.upstox-fno.auto-expand-initial-ms:20000}")
    public void tick() { reconcile(); }

    /**
     * Best effort and backpressured. A source or socket error retains existing
     * subscriptions; no retry loop can change broker order permissions.
     */
    synchronized void reconcile() {
        Instant now = clock.instant();
        if (!configValid) {
            lastState = "WATCHLIST_NOT_CONFIGURED_OR_INVALID";
            return;
        }
        if (!displayRights || !source.enabled()) {
            lastState = "DISPLAY_OR_SOURCE_NOT_VERIFIED";
            return;
        }
        if (!calendar.isInsideFnoSession(now)) {
            expiryCursor.clear();
            nextTarget=0;
            lastState = "MARKET_CLOSED";
            return;
        }
        if (now.isBefore(nextAttempt)) {
            lastState = "COOLDOWN";
            return;
        }
        var status = feed.status();
        if (!"CONNECTED".equals(status.state())) {
            lastState = "WAITING_FOR_CONNECTED_SOCKET";
            return;
        }
        if (status.subscriptions() >= feed.subscriptionLimit()) {
            lastState = "CAPACITY_REACHED";
            return;
        }
        var master = catalog.universeStatus();
        if (!"LOADED".equals(master.state()) || master.sha256() == null ||
                master.fetchedAt() == null || now.isBefore(master.fetchedAt()) ||
                now.isAfter(master.fetchedAt().plus(Duration.ofHours(36)))) {
            lastState = "BOD_CATALOG_UNVERIFIED";
            return;
        }

        LocalDate today = now.atZone(IST).toLocalDate();
        String underlying = configured.get(Math.floorMod(nextTarget,configured.size()));
        nextTarget++; // A missing underlying must not starve the remaining watchlist.
        nextAttempt = now.plus(COOLDOWN);
        try {
            var rows = catalog.livePlanningCandidates(underlying);
            if (rows.isEmpty()) {
                lastState = "UNDERLYING_NOT_LISTED";
                nextAttempt = now.plus(FAILURE_BACKOFF);
                return;
            }
            var expiries=expiryCandidates(rows,today);
            if(expiries.isEmpty()){
                lastState="NO_VERIFIED_LISTED_OPTION_EXPIRY";
                nextAttempt=now.plus(FAILURE_BACKOFF);
                return;
            }
            int cursor=expiryCursor.getOrDefault(underlying,0);
            var expiry=expiries.get(Math.floorMod(cursor,expiries.size()));
            expiryCursor.put(underlying,cursor+1); // Also advance on failed provider reads.
            var snapshot = source.currentFnoOptionChain(underlying, expiry);
            int budget=expiryBudget(feed.subscriptionLimit(),status.subscriptions(),configured.size());
            if(budget<2){
                lastState="CAPACITY_REACHED";
                return;
            }
            // Futures are only reserved on the first tenor; a tight option budget must still contain a full CE/PE pair.
            var planningRows=expiry.equals(expiries.getFirst())&&budget>=4?rows:rows.stream().filter(c->!"FUT".equals(c.type())).toList();
            var keys = UpstoxFnoListedSubscriptionPlanner.plan(planningRows,snapshot,underlying,expiry,today,budget);
            if (keys.isEmpty()) {
                lastState = "NO_MATCHED_CURRENT_CONTRACTS";
                nextAttempt = now.plus(FAILURE_BACKOFF);
                return;
            }
            // Same connection, exact provider-listed keys. The socket tracks
            // idempotence and never marks any key FRESH until an exchange tick.
            feed.subscribeAdditionalListed(keys);
            lastState = "ADD_SENT_AWAITING_EXCHANGE_TICKS";
        } catch (RuntimeException unavailable) {
            nextAttempt = now.plus(FAILURE_BACKOFF);
            // Stable codes only: no provider messages, credentials or URLs.
            lastState = "PROVIDER_OR_SOCKET_UNAVAILABLE";
        }
    }
    /** Source-listed near and farther tenors; no fabricated monthly label. */
    static List<LocalDate> expiryCandidates(List<UpstoxFnoInstrumentUniverse.Contract> rows,LocalDate today){
        var dates=rows.stream().filter(c->("CE".equals(c.type())||"PE".equals(c.type()))&&c.expiry()!=null
            &&!c.expiry().isBefore(today)&&!c.expiry().isAfter(today.plusDays(45)))
            .map(UpstoxFnoInstrumentUniverse.Contract::expiry).distinct().sorted().toList();
        return UpstoxFnoAutoMarketFeed.subscriptionExpiries(dates,today);
    }

    /** Leave capacity for every configured underlying and its alternate maturities. */
    static int expiryBudget(int limit,int subscribed,int underlyings){
        if(underlyings<1||subscribed>=limit)return 0;
        int extra=Math.max(0,limit-UpstoxFnoV3LiveFeedService.MAX_INITIAL_SUBSCRIPTIONS);
        int fair=Math.max(4,(extra/(underlyings*3)/2)*2);
        return Math.min(Math.min(fair,limit-subscribed),UpstoxFnoV3LiveFeedService.MAX_INCREMENTAL_KEYS);
    }

}
