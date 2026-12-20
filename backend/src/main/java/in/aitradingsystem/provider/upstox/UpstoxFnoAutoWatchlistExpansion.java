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
    private static final Duration COOLDOWN = Duration.ofSeconds(15);
    private static final Duration FAILURE_BACKOFF = Duration.ofMinutes(3);
    private final UpstoxAnalyticsSource source;
    private final FnoFuturesContractRegistry catalog;
    private final UpstoxFnoV3LiveFeedService feed;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean displayRights;
    private final List<String> configured;
    private final boolean configValid;
    private final boolean discoverUniverse;
    private UpstoxFnoAutoMarketFeed autoFeed;
    @Autowired(required=false)
    void setAutoFeed(UpstoxFnoAutoMarketFeed autoFeed){this.autoFeed=autoFeed;}
    private List<String> targetSnapshot=List.of();
    private String targetDigest;
    private LocalDate targetSession;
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
            @Value("${minttick.upstox-fno.auto-expand-underlyings:NSE_INDEX|Nifty Bank;NSE_INDEX|Nifty 50}")
            String targetKeys,
            @Value("${minttick.upstox-fno.auto-expand-discover-universe:false}") boolean discoverUniverse) {
        this(source, catalog, feed, calendar, Clock.systemUTC(),
            displayRights, targetKeys,discoverUniverse);
    }

    UpstoxFnoAutoWatchlistExpansion(UpstoxAnalyticsSource source,
            FnoFuturesContractRegistry catalog,
            UpstoxFnoV3LiveFeedService feed,
            MarketSessionCalendar calendar, Clock clock,
            boolean displayRights, String targetKeys) {
        this(source,catalog,feed,calendar,clock,displayRights,targetKeys,false);
    }
    UpstoxFnoAutoWatchlistExpansion(UpstoxAnalyticsSource source,
            FnoFuturesContractRegistry catalog,UpstoxFnoV3LiveFeedService feed,
            MarketSessionCalendar calendar,Clock clock,boolean displayRights,String targetKeys,boolean discoverUniverse){
        this.discoverUniverse=discoverUniverse;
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
        this.configValid = valid || discoverUniverse && (targetKeys==null||targetKeys.isBlank());
        this.configured = valid ? List.copyOf(cleaned) : List.of();
    }

    public synchronized State status() {
        return new State(lastState, (discoverUniverse?targetSnapshot.size():configured.size()), nextTarget,
            nextAttempt, false);
    }

    @Scheduled(
        fixedDelayString = "${minttick.upstox-fno.auto-expand-check-ms:15000}",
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
            expiryCursor.clear();targetSnapshot=List.of();targetDigest=null;targetSession=null;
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
        if(autoFeed!=null){
            if(!autoFeed.status().autoOwned()){lastState="MANUAL_FEED_CONTROL";return;}
            try{
                if(autoFeed.hasUncoveredHeld(now)){lastState="OPEN_POSITIONS_FIRST";return;}
            }catch(RuntimeException unavailable){lastState="OPEN_POSITION_COVERAGE_UNVERIFIED";return;}
        }
        int capacity=feed.availablePrimarySubscriptionCapacity();
        if (status.subscriptions() >= feed.subscriptionLimit()||capacity<2) {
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
        List<String> targets=configured;
        if(discoverUniverse){
            if(!today.equals(targetSession)||!master.sha256().equals(targetDigest)){
                var snapshot=catalog.loadedUniverseSnapshot();
                if(snapshot.isEmpty()){lastState="BOD_CATALOG_UNVERIFIED";return;}
                targetSnapshot=targetUnderlyings(configured,snapshot.get().catalog().byUnderlying(),today,feed.subscriptionLimit());
                targetSession=today;targetDigest=master.sha256();nextTarget=0;expiryCursor.clear();
            }
            targets=targetSnapshot;
        }
        if(targets.isEmpty()){lastState="NO_LISTED_WATCHLIST_TARGETS";return;}
        String underlying = targets.get(Math.floorMod(nextTarget,targets.size()));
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
            // Plan enough ATM/liquid pairs to use the final free slots even when earlier rounds overlap.
            int budget=expiryBudget(feed.subscriptionLimit(),0,targets.size());
            if(budget<2){
                lastState="CAPACITY_REACHED";
                return;
            }
            // Futures are only reserved on the first tenor; a tight option budget must still contain a full CE/PE pair.
            var planningRows=expiry.equals(expiries.getFirst())&&budget>=4?rows:rows.stream().filter(c->!"FUT".equals(c.type())).toList();
            var keys = UpstoxFnoListedSubscriptionPlanner.planMind(planningRows,snapshot,underlying,expiry,today,budget);
            if (keys.isEmpty()) {
                lastState = "NO_MATCHED_CURRENT_CONTRACTS";
                nextAttempt = now.plus(FAILURE_BACKOFF);
                return;
            }
            // Same connection, exact provider-listed keys. The socket tracks
            // idempotence and never marks any key FRESH until an exchange tick.
            var additions=selectAdditionalKeys(keys,planningRows,k->feed.tracksKey(k)||feed.hasActiveFnoSubscription(k),capacity);
            if(additions.isEmpty()){
                lastState="TARGET_ALREADY_SUBSCRIBED_OR_CAPACITY_RESERVED";
                return;
            }
            feed.subscribeAdditionalListed(additions);
            lastState = "ADD_SENT_AWAITING_EXCHANGE_TICKS";
        } catch (RuntimeException unavailable) {
            nextAttempt = now.plus(FAILURE_BACKOFF);
            // Stable codes only: no provider messages, credentials or URLs.
            lastState = "PROVIDER_OR_SOCKET_UNAVAILABLE";
        }
    }
    /** Keep pairs complete even when a planned key is already on the socket.
     * Only newly required identities consume the remaining subscription budget. */
    static List<String> selectAdditionalKeys(List<String> planned,List<UpstoxFnoInstrumentUniverse.Contract> rows,
            java.util.function.Predicate<String> tracked,int capacity){
        var byKey=new HashMap<String,UpstoxFnoInstrumentUniverse.Contract>();
        for(var c:rows)byKey.put(c.instrumentKey(),c);
        var result=new ArrayList<String>();
        for(int i=0;i<planned.size();i++){
            var a=byKey.get(planned.get(i));
            if(a==null)continue;
            List<String> group;
            if("FUT".equals(a.type()))group=List.of(a.instrumentKey());
            else{
                if(!"CE".equals(a.type())||i+1>=planned.size())continue;
                var b=byKey.get(planned.get(i+1));
                if(b==null||!"PE".equals(b.type())||!a.expiry().equals(b.expiry())
                    ||a.strikePrice().compareTo(b.strikePrice())!=0)continue;
                i++;group=List.of(a.instrumentKey(),b.instrumentKey());
            }
            var missing=group.stream().filter(k->!tracked.test(k)).toList();
            if(result.size()+missing.size()<=capacity)result.addAll(missing);
        }
        return List.copyOf(result);
    }

    /** One session's bounded target universe: configured names first, then listed
     * indices, then stock options. The full master remains discoverable; stream
     * capacity is shared in small groups rather than promising every strike. */
    static List<String> targetUnderlyings(List<String> configured,Map<String,List<UpstoxFnoInstrumentUniverse.Contract>> catalog,
            LocalDate today,int limit){
        int max=Math.min(128,Math.max(configured.size(),Math.max(0,limit-UpstoxFnoV3LiveFeedService.MAX_INITIAL_SUBSCRIPTIONS)/24));
        var listed=catalog.entrySet().stream().filter(e->e.getKey().startsWith("NSE_INDEX|")||e.getKey().startsWith("NSE_EQ|"))
            .filter(e->e.getValue().stream().anyMatch(c->("CE".equals(c.type())||"PE".equals(c.type()))
                &&c.expiry()!=null&&!c.expiry().isBefore(today)&&!c.expiry().isAfter(today.plusDays(45))))
            .map(Map.Entry::getKey)
            .sorted(java.util.Comparator.comparing((String k)->!k.startsWith("NSE_INDEX|")).thenComparing(k->k)).toList();
        var chosen=new java.util.LinkedHashSet<String>();
        for(var key:configured)if(listed.contains(key))chosen.add(key);
        for(var key:listed){if(chosen.size()>=max)break;chosen.add(key);}
        return List.copyOf(chosen);
    }

    /** Source-listed near and farther tenors; no fabricated monthly label. */
    static List<LocalDate> expiryCandidates(List<UpstoxFnoInstrumentUniverse.Contract> rows,LocalDate today){
        var dates=rows.stream().filter(c->("CE".equals(c.type())||"PE".equals(c.type()))&&c.expiry()!=null
            &&!c.expiry().isBefore(today)&&!c.expiry().isAfter(today.plusDays(45)))
            .map(UpstoxFnoInstrumentUniverse.Contract::expiry).distinct().sorted().toList();
        if(dates.size()<=3)return dates;
        if(rows.stream().noneMatch(c->dates.contains(c.expiry())&&c.weekly()))
            return UpstoxFnoAutoMarketFeed.subscriptionExpiries(dates,today);
        var nonWeekly=rows.stream().filter(c->("CE".equals(c.type())||"PE".equals(c.type()))&&!c.weekly()
                &&c.expiry()!=null&&dates.contains(c.expiry())&&c.expiry().isAfter(dates.get(1)))
            .map(UpstoxFnoInstrumentUniverse.Contract::expiry).distinct().sorted().findFirst();
        return nonWeekly.map(d->List.of(dates.getFirst(),dates.get(1),d))
            .orElseGet(()->UpstoxFnoAutoMarketFeed.subscriptionExpiries(dates,today));
    }

    /** Leave capacity for every configured underlying and its alternate maturities. */
    static int expiryBudget(int limit,int subscribed,int underlyings){
        if(underlyings<1||subscribed>=limit)return 0;
        int extra=Math.max(0,limit-UpstoxFnoV3LiveFeedService.MAX_INITIAL_SUBSCRIPTIONS);
        // The initial 64 are mostly overlapping NIFTY pairs in the focused two-index plan.
        int distributable=underlyings==2?limit:extra;
        int fair=Math.max(4,(distributable/(underlyings*3)/2)*2);
        return Math.min(Math.min(fair,limit-subscribed),UpstoxFnoV3LiveFeedService.MAX_INCREMENTAL_KEYS);
    }

}
