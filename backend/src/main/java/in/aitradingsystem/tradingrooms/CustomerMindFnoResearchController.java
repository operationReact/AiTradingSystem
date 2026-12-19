package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataRepository;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only Mind F&O research: the same authenticated, permission-gated Upstox
 * discovery used by Markets plus completed, source-attributed NIFTY daily bars.
 * Never sends PAPER or LIVE orders; no guessed expiries, contracts or quotes.
 */
@RestController
@RequestMapping("/api/customer/mind/v1")
public final class CustomerMindFnoResearchController {
    private static final String UNDERLYING = FnoLongOptionCrossoverV1.UNDERLYING;
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime SESSION_CLOSE = LocalTime.of(15, 30);
    private static final Duration MAX_QUOTE_AGE = Duration.ofSeconds(15);
    private static final Set<String> INDEX_TYPES = Set.of("INDEX", "IDX", "AMXIDX");
    private static final Set<String> ALLOWED_BAR_SOURCES =
        Set.of("ANGEL_ONE_SMARTAPI", "UPSTOX_ANALYTICS");
    private static final MathContext MC = MathContext.DECIMAL64;

    private final CustomerFnoDiscoveryController discovery;
    private final InstrumentMasterService instruments;
    private final MarketDataRepository candles;
    private final UpstoxAnalyticsSource analytics;
    private final Clock clock;
    private volatile IndexHistory cachedIndexHistory;
    private volatile IndexHistory cachedIntradayHistory;
    @org.springframework.beans.factory.annotation.Value("${app.mind.fno-intraday-experimental.enabled:false}")
    private boolean intradayExperimental;
    private FnoIvRankResearchService ivRank;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setIvRank(FnoIvRankResearchService service){this.ivRank=service;}

    @org.springframework.beans.factory.annotation.Value("${minttick.fno-research.india-vix-rights-verified:false}")
    private boolean indiaVixRights;
    private Instant vixCheckedAt;
    private UpstoxAnalyticsSource.IndiaVix latestVix;
    private synchronized UpstoxAnalyticsSource.IndiaVix indiaVix(Instant now){
        if(!indiaVixRights)return null;
        if(vixCheckedAt!=null&&!now.isBefore(vixCheckedAt)&&now.isBefore(vixCheckedAt.plusSeconds(30)))
            return latestVix;
        vixCheckedAt=now;latestVix=null;
        try{latestVix=analytics.indiaVix(now).orElse(null);}catch(RuntimeException unavailable){/* unavailable, not zero */}
        return latestVix;
    }
    public record OptionsIntelligence(MindOptionIntelligence.Snapshot market, String regime, Instant regimeBar,
                                     UpstoxAnalyticsSource.IndiaVix indiaVix, boolean liveMoney,
                                     MindOptionMarketAnalytics.FullChain fullChain,
                                     List<MindOptionMarketAnalytics.ExpirySlice> surface, String termStructure,
                                     MindOptionMarketAnalytics.ExpiryDay expiryDay,
                                     MindOptionMarketAnalytics.Liquidity liquidity,
                                     MindOptionMarketAnalytics.Volatility volatility, String events,
                                     List<MindOptionEventGate.Event> upcomingEvents) {
        public OptionsIntelligence(MindOptionIntelligence.Snapshot market, String regime, Instant regimeBar,
                                   UpstoxAnalyticsSource.IndiaVix indiaVix, boolean liveMoney) {
            this(market,regime,regimeBar,indiaVix,liveMoney,null,List.of(),"UNAVAILABLE",null,null,null,EVENTS_UNAVAILABLE,List.of());
        }
    }
    /** No automatic event feed exists; events come only from the operator-attested calendar. */
    static final String EVENTS_UNAVAILABLE="UNAVAILABLE_NO_VALIDATED_EVENT_FEED";
    static final String EVENTS_ATTESTED="OPERATOR_ATTESTED_CALENDAR";
    static final String EVENTS_NONE="NO_ATTESTED_EVENTS_IN_WINDOW";
    /** In-memory fallback of the persisted ATM IV observations (see recordIv). */
    private final java.util.ArrayDeque<Double> ivHistory=new java.util.ArrayDeque<>();
    private Instant lastIvAt=Instant.EPOCH;
    private org.springframework.jdbc.core.simple.JdbcClient ivStore;
    static String eventStatus(List<MindOptionEventGate.Event> events){
        return events==null?EVENTS_UNAVAILABLE:events.isEmpty()?EVENTS_NONE:EVENTS_ATTESTED;
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setIvStore(org.springframework.jdbc.core.simple.JdbcClient jdbc){this.ivStore=jdbc;}
    /**
     * One ATM IV observation per minute, persisted when a database is available
     * (survives restarts), and the last 120 observations of the current session
     * window for the trend label. Without a store the history is process-local.
     */
    private synchronized List<Double> recordIv(BigDecimal atmIv,LocalDate expiry,Instant now){
        boolean due=atmIv!=null&&atmIv.signum()>0&&atmIv.compareTo(BigDecimal.valueOf(500))<=0&&!now.isBefore(lastIvAt.plusSeconds(60));
        if(due){
            ivHistory.addLast(atmIv.doubleValue());lastIvAt=now;
            while(ivHistory.size()>120)ivHistory.removeFirst();
        }
        var store=ivStore;
        if(store==null)return List.copyOf(ivHistory);
        try{
            if(due&&expiry!=null)store.sql("""
                INSERT INTO mind_option_iv_observation(underlying_key,observed_at,expiry,atm_iv) VALUES(:u,:at,:e,:iv)
                ON CONFLICT DO NOTHING
                """).param("u",UNDERLYING).param("at",java.sql.Timestamp.from(now)).param("e",expiry).param("iv",atmIv).update();
            var rows=store.sql("""
                SELECT atm_iv FROM (SELECT atm_iv,observed_at FROM mind_option_iv_observation
                  WHERE underlying_key=:u AND observed_at<=:now AND observed_at>=:since ORDER BY observed_at DESC LIMIT 120) r
                ORDER BY observed_at
                """).param("u",UNDERLYING).param("now",java.sql.Timestamp.from(now))
                .param("since",java.sql.Timestamp.from(now.minus(Duration.ofHours(8)))).query(BigDecimal.class).list();
            return rows.stream().map(BigDecimal::doubleValue).toList();
        }catch(RuntimeException unavailable){return List.copyOf(ivHistory);}
    }

    /** Existing authenticated display gate, no PAPER control or broker order authority. */
    @GetMapping("/fno-intelligence")
    public ResponseEntity<OptionsIntelligence> intelligence(Authentication authentication){
        Instant now=clock.instant();
        var cap=discovery.capability(authentication).getBody();
        if(cap==null||!cap.displayRightsVerified()||!cap.contractDiscoveryVerified()||!cap.sourceReady()||!cap.marketOpen())
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OptionsIntelligence(null,"UNAVAILABLE",null,null,false));
        var expiry=discovery.expiries(authentication).getBody();
        var today=now.atZone(IST).toLocalDate();
        if(expiry==null||!"VERIFIED".equals(expiry.status())||!UNDERLYING.equals(expiry.underlyingKey())||expiry.expiries()==null)
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OptionsIntelligence(null,"UNAVAILABLE",null,null,false));
        var nearest=expiry.expiries().stream().filter(d->d!=null&&!d.isBefore(today)&&!d.isAfter(today.plusDays(45))).min(LocalDate::compareTo);
        if(nearest.isEmpty())return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OptionsIntelligence(null,"UNAVAILABLE",null,null,false));
        var market=discovery.market(nearest.get(),authentication).getBody();
        BasketRegime regime=null;
        try{regime=basketRegime(now);}catch(RuntimeException unavailable){/* report unknown regime */}
        var mark=MindOptionIntelligence.inspect(market,regime==null?market==null?null:market.underlyingReferenceSpot():regime.anchor(),
            ivRank==null?null:ivRank.context(clock.instant()),clock.instant());
        // Full-chain and surface statistics from the cached V2 chain snapshots of up to three listed expiries.
        MindOptionMarketAnalytics.FullChain full=null;
        var slices=new ArrayList<MindOptionMarketAnalytics.ExpirySlice>();
        var listed=expiry.expiries().stream().filter(d->d!=null&&!d.isBefore(today)&&!d.isAfter(today.plusDays(45))).sorted().limit(3).toList();
        for(var d:listed){
            try{
                var chain=discovery.internalChainReference(d);
                if(d.equals(nearest.get()))full=MindOptionMarketAnalytics.fullChain(chain);
                var slice=MindOptionMarketAnalytics.slice(chain,today);
                if(slice!=null)slices.add(slice);
            }catch(RuntimeException unavailable){/* that expiry stays absent */}
        }
        var spot=market==null?null:market.underlyingReferenceSpot();
        var expiryDay=MindOptionMarketAnalytics.expiryDay(nearest.get(),today,spot,mark.atmStraddleMid());
        List<CustomerPaperFnoMarketController.Strike> nearAtm=market==null||market.strikes()==null||spot==null?List.of():
            market.strikes().stream().filter(r->r!=null&&r.strikePrice()!=null)
                .sorted(Comparator.comparing(r->r.strikePrice().subtract(spot).abs())).limit(24).toList();
        List<Double> closes=List.of();
        try{closes=fetchIndexBars(now).stream().filter(c->c!=null&&c.close()!=null&&c.time()!=null)
                .sorted(Comparator.comparing(UpstoxAnalyticsSource.Candle::time)).map(c->c.close().doubleValue()).toList();}
        catch(RuntimeException unavailable){/* realized volatility stays null */}
        List<MindOptionEventGate.Event> events=null;
        if(ivStore!=null){
            try{events=MindOptionEventGate.load(ivStore,now,14);}catch(RuntimeException unavailable){events=null;}
        }
        var volatility=MindOptionMarketAnalytics.volatility(closes,mark.atmIv(),recordIv(mark.atmIv(),nearest.get(),now));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OptionsIntelligence(mark,
            regime==null?"UNCLASSIFIED":regime.kind(),regime==null?null:regime.bar(),indiaVix(clock.instant()),false,
            full,List.copyOf(slices),MindOptionMarketAnalytics.termStructure(slices),expiryDay,
            MindOptionMarketAnalytics.liquidity(nearAtm),volatility,eventStatus(events),events==null?List.of():List.copyOf(events)));
    }

    private record IndexHistory(Instant fetchedAt, List<UpstoxAnalyticsSource.Candle> bars) {}

    public CustomerMindFnoResearchController(CustomerFnoDiscoveryController discovery,
            InstrumentMasterService instruments, MarketDataRepository candles,
            UpstoxAnalyticsSource analytics, Clock clock) {
        this.discovery = discovery;
        this.instruments = instruments;
        this.candles = candles;
        this.analytics = analytics;
        this.clock = clock;
    }

    public record FnoResearch(String contractVersion, Instant evaluatedAt,
        String underlyingKey, String status, String signal, String reasonCode,
        String strategyId, String candleSource, int completedCandles,
        Instant latestCompletedCloseAt, String quoteSource, LocalDate expiry,
        BigDecimal strike, String instrumentKey, Integer lotSize,
        BigDecimal bid, BigDecimal ask, BigDecimal ltp, Long openInterest,
        BigDecimal iv, BigDecimal delta, BigDecimal theta, BigDecimal gamma, BigDecimal vega,
        Instant exchangeAt, Instant observedAt,
        boolean executable, boolean orderPlaced) {}

    @GetMapping("/fno-evaluation")
    public ResponseEntity<FnoResearch> evaluate(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(inspect(authentication));
    }

    FnoResearch inspect(Authentication authentication) {
        return inspectInternal(authentication, false, false, false);
    }

    /** Worker may call this only after an owner-scoped, opted-in PAPER room is verified. */
    FnoResearch inspectForOwnedPaperWorker() {
        return inspectInternal(null, true, intradayExperimental, false);
    }

    /** Directional analysis, independent of room opt-in, execution mode and quote eligibility.
     * The scheduler retains only the derived decision, never a contract quote. */
    FnoResearch inspectForAnalysis(boolean intraday) {
        return inspectInternal(null, true, intraday, true);
    }

    private FnoResearch inspectInternal(Authentication authentication, boolean worker,
            boolean experimental, boolean analysisOnly) {
        Instant now = clock.instant();
        // This call performs the existing Cognito customer/active-account check.
        var cap = worker ? discovery.internalCapability()
            : discovery.capability(authentication).getBody();
        if (cap == null || !cap.sourceReady()) return blocked(now, "FNO_SOURCE_UNAVAILABLE", 0, null, null);
        if (!cap.displayRightsVerified() || !cap.contractDiscoveryVerified())
            return blocked(now, "FNO_DISPLAY_RIGHTS_NOT_VERIFIED", 0, null, null);
        if (!analysisOnly && !cap.feedConfigured()) return blocked(now, "FNO_V3_NOT_CONFIGURED", 0, null, null);
        if (!cap.marketOpen()) return noTrade(now, "MARKET_CLOSED", 0, null, null);

        // Dates are read from the actual Upstox source, never computed from a calendar.
        CustomerPaperFnoMarketController.Expiries expiryListing;
        try {
            expiryListing = worker ? discovery.internalExpiries()
                : discovery.expiries(authentication).getBody();
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) throw ex;
            return blocked(now, "FNO_EXPIRY_SOURCE_UNAVAILABLE", 0, null, null);
        }
        if (expiryListing == null || !"VERIFIED".equals(expiryListing.status())
                || !UNDERLYING.equals(expiryListing.underlyingKey())
                || expiryListing.expiries() == null || expiryListing.expiries().isEmpty())
            return blocked(now, "FNO_LISTED_EXPIRIES_UNAVAILABLE", 0, null, null);
        LocalDate today = now.atZone(IST).toLocalDate();
        Optional<LocalDate> expiry = expiryListing.expiries().stream()
            .filter(d -> d != null && !d.isBefore(today) && !d.isAfter(today.plusDays(90)))
            .sorted().findFirst();
        if (expiry.isEmpty()) return blocked(now, "FNO_LISTED_EXPIRIES_UNAVAILABLE", 0, null, null);

        // Exact, active NIFTY index identity. Never substitute NIFTY futures
        // or an arbitrary cash equity instrument for underlying index candles.
        Instrument index = findNiftyIndex();
        List<MarketCandle> stored = List.of();
        if (index != null) {
            try {
                stored = candles.recentCandles(index.id(), "ONE_DAY", 64);
            } catch (RuntimeException unavailable) {
                // The existing index store is optional. The Upstox source is
                // independently queried below; no fabricated fallback bars.
            }
        }
        var completed = new ArrayList<FnoLongOptionCrossoverV1.CompletedBar>();
        String candleSource = null;
        Instant latestClose = null;
        LocalDate previousSession = null;
        if (experimental) {
            try {
                var snapshot=fetchIntradayBars(now);
                var session=FnoIntradayOptionResearchV1.completed(snapshot.bars(),snapshot.fetchedAt(),clock.instant());
                // Warm the EMAs with the previous completed session so signals are
                // available from the first bars of the day, not only after ~3 hours.
                if(!session.isEmpty())completed.addAll(previousSessionWarmup(now));
                completed.addAll(session);
                candleSource=FnoIntradayOptionResearchV1.SOURCE;
                latestClose=session.isEmpty()?null:session.getLast().exchangeCloseAt();
            } catch(RuntimeException unavailable) {
                return blocked(now,"NIFTY_INTRADAY_PROVIDER_UNAVAILABLE",0,null,null);
            }
            if(completed.size()<35)
                return blocked(now,"NIFTY_INTRADAY_WARMUP_OR_INCOMPLETE",completed.size(),latestClose,candleSource);
        }
        if (!experimental && stored.size() >= 35) for (MarketCandle row : stored) {
            if (row == null || row.candleTime() == null || row.fetchedAt() == null
                    || row.close() == null || row.close().signum() <= 0
                    || row.instrumentId() != index.id()
                    || !"NSE".equals(row.exchange())
                    || !"ONE_DAY".equals(row.interval())
                    || row.source() == null || !ALLOWED_BAR_SOURCES.contains(row.source())
                    || (candleSource != null && !candleSource.equals(row.source())))
                return blocked(now, "NIFTY_CANDLE_PROVENANCE_INVALID", completed.size(), latestClose, candleSource);
            LocalDate day = row.candleTime().atZone(IST).toLocalDate();
            Instant closeAt = day.atTime(SESSION_CLOSE).atZone(IST).toInstant();
            if (day.equals(previousSession) || (latestClose != null && !closeAt.isAfter(latestClose))
                    || row.candleTime().isAfter(closeAt) || row.fetchedAt().isBefore(closeAt)
                    || row.fetchedAt().isAfter(now) || closeAt.isAfter(now))
                return blocked(now, "NIFTY_CANDLE_NOT_COMPLETED_AS_OF", completed.size(), latestClose, candleSource);
            completed.add(new FnoLongOptionCrossoverV1.CompletedBar(closeAt, row.fetchedAt(), row.close()));
            candleSource = row.source();
            latestClose = closeAt;
            previousSession = day;
        }
        if (!experimental && completed.isEmpty()) {
            // Many existing Angel One archives contain NSE_EQ equities only.
            // Read NIFTY index history directly from the SAME approved Upstox
            // Analytics Token source as the option chain. No persistence.
            final List<UpstoxAnalyticsSource.Candle> sourceBars;
            try {
                sourceBars = fetchIndexBars(now);
            } catch (RuntimeException unavailable) {
                return blocked(now, "NIFTY_INDEX_PROVIDER_UNAVAILABLE", 0, null, null);
            }
            for (var row : sourceBars) {
                if (row == null || row.time() == null || row.close() == null
                        || row.close().signum() <= 0)
                    return blocked(now, "NIFTY_INDEX_PROVIDER_BAR_INVALID",
                        completed.size(), latestClose, candleSource);
                LocalDate day = row.time().atZone(IST).toLocalDate();
                Instant closeAt = day.atTime(SESSION_CLOSE).atZone(IST).toInstant();
                if (closeAt.isAfter(now)) continue; // Never treat today's open bar as complete.
                if (latestClose != null && !closeAt.isAfter(latestClose)
                        || row.time().isAfter(closeAt))
                    return blocked(now, "NIFTY_INDEX_PROVIDER_BAR_INVALID",
                        completed.size(), latestClose, candleSource);
                completed.add(new FnoLongOptionCrossoverV1.CompletedBar(closeAt, now, row.close()));
                latestClose = closeAt;
            }
            candleSource = completed.isEmpty() ? null : "UPSTOX_ANALYTICS";
        }
        if (completed.size() < 35)
            return blocked(now, "NIFTY_INDEX_HISTORY_INSUFFICIENT",
                completed.size(), latestClose, candleSource);
        Instant decisionAt=experimental?clock.instant():now;
        var decision = FnoLongOptionCrossoverV1.evaluate(UNDERLYING,
            candleSource != null, List.copyOf(completed), decisionAt);
        if (decision.status() == FnoLongOptionCrossoverV1.Status.BLOCKED_DATA ||
                decision.status() == FnoLongOptionCrossoverV1.Status.BLOCKED_RIGHTS)
            return blocked(now, decision.reason(), completed.size(), latestClose, candleSource);
        if (decision.status() == FnoLongOptionCrossoverV1.Status.NO_CROSSOVER)
            return noTrade(now, decision.reason(), completed.size(), latestClose, candleSource);

        if (analysisOnly) {
            if (experimental && !FnoIntradayOptionResearchV1.freshClose(latestClose,decisionAt))
                return blocked(decisionAt,"NIFTY_INTRADAY_SIGNAL_EXPIRED",completed.size(),latestClose,candleSource);
            // Direction is a research observation, not a selected contract or execution instruction.
            return new FnoResearch("mind.option-direction.v1",decisionAt,UNDERLYING,
                "RESEARCH_CANDIDATE","CE".equals(decision.optionType())?"BUY_CALL_RESEARCH":"BUY_PUT_RESEARCH",
                decision.reason(),decision.strategyId(),candleSource,completed.size(),latestClose,
                null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,false,false);
        }

        // Only after a real crossover, inspect the SAME real source/expiry/quotes
        // visible in Markets. No REST chain prices or synthesized order quotes.
        CustomerPaperFnoMarketController.Market market;
        try {
            market = worker ? discovery.internalPaperMarket(expiry.get())
                : discovery.market(expiry.get(), authentication).getBody();
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) throw ex;
            return blocked(now, "FNO_QUOTE_SOURCE_UNAVAILABLE", completed.size(), latestClose, candleSource);
        }
        if (market == null || !UNDERLYING.equals(market.underlyingKey())
                || !expiry.get().equals(market.expiry())
                || !"UPSTOX_ANALYTICS".equals(market.source())
                || !"FRESH_QUOTES".equals(market.status()) || !market.displayRightsVerified()
                || market.liveOrderEnabled() || market.strikes() == null)
            return blocked(now, "FNO_FRESH_QUOTE_UNAVAILABLE", completed.size(), latestClose, candleSource);

        Instant quoteAt=experimental?clock.instant():now;
        if(experimental&&!FnoIntradayOptionResearchV1.freshClose(latestClose,quoteAt))
            return blocked(quoteAt,"NIFTY_INTRADAY_SIGNAL_EXPIRED",completed.size(),latestClose,candleSource);
        // A small call/put mid-price gap is only an ATM estimate, not an
        // independently observed index spot or a claim of optimal strike.
        var selected = market.strikes().stream()
            .filter(s -> s != null && s.strikePrice() != null && s.strikePrice().signum() > 0
                && fresh(s.call(), quoteAt) && fresh(s.put(), quoteAt)
                && s.call().lotSize() == s.put().lotSize())
            .min(Comparator.comparing(s -> midpoint(s.call()).subtract(midpoint(s.put())).abs()))
            .orElse(null);
        if (selected == null) return blocked(now, "FNO_PAIRED_FRESH_QUOTES_UNAVAILABLE",
            completed.size(), latestClose, candleSource);
        var leg = "CE".equals(decision.optionType()) ? selected.call() : selected.put();
        if (!decision.optionType().equals(leg.side()))
            return blocked(now, "FNO_CONTRACT_SIDE_MISMATCH", completed.size(), latestClose, candleSource);
        return new FnoResearch(experimental?FnoIntradayOptionResearchV1.CONTRACT:"mind.fno-research.v1", quoteAt, UNDERLYING,
            "RESEARCH_CANDIDATE", "CE".equals(leg.side()) ? "BUY_CALL_RESEARCH" : "BUY_PUT_RESEARCH",
            decision.reason(), decision.strategyId(), candleSource, completed.size(),
            latestClose, "UPSTOX_V3_EXCHANGE_TIMED", expiry.get(), selected.strikePrice(),
            leg.instrumentKey(), leg.lotSize(), leg.bid(), leg.ask(), leg.ltp(), leg.openInterest(),
            leg.iv(), leg.delta(), leg.theta(), leg.gamma(), leg.vega(),
            leg.exchangeAt(), leg.observedAt(), false, false);
    }

    record BasketRegime(String kind,Instant bar,BigDecimal anchor) {}
    /** Experimental same-session regime observations, not calibrated predictions. */
    BasketRegime basketRegime(Instant now) {
        var snapshot=fetchIntradayBars(now);
        return classifyRegime(FnoIntradayOptionResearchV1.completed(snapshot.bars(),snapshot.fetchedAt(),clock.instant()));
    }
    /** The same regime rules on another listed underlying's own same-session 5-minute bars. */
    BasketRegime basketRegime(String underlying,Instant now) {
        if(underlying==null||UNDERLYING.equals(underlying))return basketRegime(now);
        var snapshot=fetchIntradayBars(underlying,now);
        return classifyRegime(FnoIntradayOptionResearchV1.completed(snapshot.bars(),snapshot.fetchedAt(),clock.instant()));
    }
    /** Source-authorized regime using the current underlying's completed intraday bars. */
    BasketRegime analysisIntradayRegime(String underlying,Instant now){
        var snap=FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?fetchIntradayBars(now):fetchIntradayBars(underlying,now);
        var bars=FnoIntradayOptionResearchV1.completed(snap.bars(),snap.fetchedAt(),clock.instant());
        if(bars.size()<12||!FnoIntradayOptionResearchV1.freshClose(bars.getLast().exchangeCloseAt(),clock.instant()))
            throw new IllegalStateException("Completed intraday regime unavailable");
        var regime=classifyRegime(bars);
        return regime==null?new BasketRegime("UNCLASSIFIED",bars.getLast().exchangeCloseAt(),bars.getLast().close()):regime;
    }
    private final java.util.Map<String,IndexHistory> otherIntraday=new java.util.concurrent.ConcurrentHashMap<>();
    private IndexHistory fetchIntradayBars(String underlying,Instant now){
        var cached=otherIntraday.get(underlying);
        if(cached!=null&&!now.isBefore(cached.fetchedAt())
                &&Duration.between(cached.fetchedAt(),now).compareTo(Duration.ofSeconds(30))<0)return cached;
        if(otherIntraday.size()>32)otherIntraday.clear();
        var rows=analytics.intradayFiveMinuteCandles(underlying,now.atZone(IST).toLocalDate());
        var snapshot=new IndexHistory(clock.instant(),List.copyOf(rows));
        otherIntraday.put(underlying,snapshot);
        return snapshot;
    }
    static BasketRegime classifyRegime(List<FnoLongOptionCrossoverV1.CompletedBar> bars) {
        if(bars.size()<12)return null;
        var window=bars.subList(bars.size()-12,bars.size());
        var old=window.subList(0,6); var recent=window.subList(6,12);
        BigDecimal first=window.getFirst().close(),last=window.getLast().close();
        BigDecimal oldRange=range(old),recentRange=range(recent);
        BigDecimal total=range(window).divide(first,MC);
        if(total.compareTo(new BigDecimal("0.003"))<=0)
            return new BasketRegime("RANGE",window.getLast().exchangeCloseAt(),last);
        // Trend persistence, distinct from a one-bar crossover. Efficiency
        // requires a directional path, not merely a large volatile range.
        BigDecimal travel=BigDecimal.ZERO;
        for(int i=1;i<window.size();i++)travel=travel.add(window.get(i).close().subtract(window.get(i-1).close()).abs());
        BigDecimal move=last.subtract(first);
        if(travel.signum()>0&&move.abs().divide(first,MC).compareTo(new BigDecimal("0.0035"))>=0
                &&move.abs().divide(travel,MC).compareTo(new BigDecimal("0.60"))>=0
                &&move.signum()==recent.getLast().close().subtract(recent.getFirst().close()).signum())
            return new BasketRegime(move.signum()>0?"TREND_UP":"TREND_DOWN",window.getLast().exchangeCloseAt(),last);
        if(recentRange.compareTo(oldRange.multiply(BigDecimal.valueOf(2)))>=0
                &&recentRange.divide(first,MC).compareTo(new BigDecimal("0.004"))>=0)
            return new BasketRegime("EXPANSION",window.getLast().exchangeCloseAt(),last);
        return null;
    }
    private static BigDecimal range(List<FnoLongOptionCrossoverV1.CompletedBar> bars) {
        var prices=bars.stream().map(FnoLongOptionCrossoverV1.CompletedBar::close).toList();
        return java.util.Collections.max(prices).subtract(java.util.Collections.min(prices));
    }

    /** Shared, bounded intraday request. Retry incomplete provider snapshots at most every 30s. */
    private volatile Warmup cachedWarmup;
    private record Warmup(LocalDate session, Instant fetchedAt, List<FnoLongOptionCrossoverV1.CompletedBar> bars) {}

    /** Previous completed NIFTY session's 5-minute closes, fetched once per day. Empty if unavailable. */
    private synchronized List<FnoLongOptionCrossoverV1.CompletedBar> previousSessionWarmup(Instant now) {
        LocalDate today=now.atZone(IST).toLocalDate();
        var cached=cachedWarmup;
        if(cached!=null&&cached.session().equals(today)&&(!cached.bars().isEmpty()
                ||Duration.between(cached.fetchedAt(),now).compareTo(Duration.ofMinutes(5))<0))return cached.bars();
        List<FnoLongOptionCrossoverV1.CompletedBar> bars=List.of();
        try {
            Instant fetchedAt=clock.instant();
            var rows=new ArrayList<>(analytics.completedNiftyIndexFiveMinuteCandles(today.minusDays(10),today.minusDays(1)));
            if(rows.stream().noneMatch(r->r==null||r.time()==null)){
                rows.sort(java.util.Comparator.comparing(UpstoxAnalyticsSource.Candle::time));
                bars=FnoIntradayOptionResearchV1.previousSession(rows,today,fetchedAt);
            }
        } catch(RuntimeException unavailable) {
            // Without warm-up the strategy falls back to same-day bars only.
        }
        cachedWarmup=new Warmup(today,now,bars);
        return bars;
    }

    private synchronized IndexHistory fetchIntradayBars(Instant now) {
        var cached=cachedIntradayHistory;
        if(cached!=null&&!now.isBefore(cached.fetchedAt())
                &&Duration.between(cached.fetchedAt(),now).compareTo(Duration.ofSeconds(30))<0)
            return cached;
        var rows=analytics.intradayNiftyIndexFiveMinuteCandles(now.atZone(IST).toLocalDate());
        var snapshot=new IndexHistory(clock.instant(),List.copyOf(rows));
        cachedIntradayHistory=snapshot;
        return snapshot;
    }

    /** One bounded index history read per five minutes, shared by all customers. */
    private synchronized List<UpstoxAnalyticsSource.Candle> fetchIndexBars(Instant now) {
        IndexHistory cache = cachedIndexHistory;
        if (cache != null && !now.isBefore(cache.fetchedAt())
                && now.isBefore(cache.fetchedAt().plus(Duration.ofMinutes(5)))) {
            return cache.bars();
        }
        LocalDate today = now.atZone(IST).toLocalDate();
        List<UpstoxAnalyticsSource.Candle> received =
            analytics.historicalNiftyIndexDailyCandles(today.minusDays(110), today);
        if (received == null || received.size() > 120) throw new IllegalStateException("NIFTY_INDEX_BAD_HISTORY");
        List<UpstoxAnalyticsSource.Candle> copy = List.copyOf(received);
        cachedIndexHistory = new IndexHistory(now, copy);
        return copy;
    }

    private Instrument findNiftyIndex() {
        for (String name : List.of("Nifty 50", "NIFTY 50", "NIFTY")) {
            Optional<Instrument> match = instruments.activeInstrumentBySymbol("NSE", name);
            if (match.isPresent()) {
                Instrument value = match.get();
                if ("NSE_CM".equals(value.exchangeSegment()) && value.expiry() == null
                        && value.instrumentType() != null
                        && INDEX_TYPES.contains(value.instrumentType().toUpperCase(java.util.Locale.ROOT)))
                    return value;
            }
        }
        return null;
    }

    private static BigDecimal midpoint(CustomerPaperFnoMarketController.Leg leg) {
        return leg.bid().add(leg.ask(), MC).divide(BigDecimal.valueOf(2), MC);
    }

    private static boolean fresh(CustomerPaperFnoMarketController.Leg leg, Instant now) {
        if (leg == null || !leg.quoteFresh() || leg.exchangeAt() == null || leg.observedAt() == null
                || leg.bid() == null || leg.ask() == null || leg.bid().signum() <= 0
                || leg.ask().compareTo(leg.bid()) < 0 || leg.lotSize() < 1
                || leg.lotSize() > 10000 || leg.instrumentKey() == null
                || !leg.instrumentKey().matches("NSE_FO\\|[A-Za-z0-9._-]{1,64}")
                || !Set.of("CE", "PE").contains(leg.side()))
            return false;
        if (leg.exchangeAt().isAfter(now) || leg.observedAt().isAfter(now)
                || leg.observedAt().isBefore(leg.exchangeAt())) return false;
        return Duration.between(leg.exchangeAt(), now).compareTo(MAX_QUOTE_AGE) <= 0
            && Duration.between(leg.observedAt(), now).compareTo(MAX_QUOTE_AGE) <= 0;
    }

    private static FnoResearch blocked(Instant now, String reason, int bars, Instant closedAt, String candleSource) {
        return base(now, "BLOCKED", "NO_TRADE", reason, bars, closedAt, candleSource);
    }

    private static FnoResearch noTrade(Instant now, String reason, int bars, Instant closedAt, String candleSource) {
        return base(now, "NO_TRADE", "NO_TRADE", reason, bars, closedAt, candleSource);
    }

    private static FnoResearch base(Instant now, String status, String signal,
            String reason, int bars, Instant closedAt, String candleSource) {
        return new FnoResearch("mind.fno-research.v1", now, UNDERLYING, status, signal,
            reason, null, candleSource, bars, closedAt,
            null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, false, false);
    }
}
