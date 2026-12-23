package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Atomic real-quote virtual baskets. Margin-sensitive structures use read-only broker estimates; never broker orders. */
@Service
@ConditionalOnProperty(name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},havingValue="true")
public class MindOptionBasketService {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final JdbcClient jdbc;
    private final CustomerFnoDiscoveryController discovery;
    private final UpstoxFnoV3LiveFeedService feed;
    private final MarketSessionCalendar calendar;
    private final CustomerMindFnoResearchController research;
    private final Clock clock;
    private final boolean enabled;
    record Wallet(long initial,long cash,boolean halted,String focus,long debt,boolean unlimited) {
        Wallet(long initial,long cash,boolean halted,String focus,long debt){this(initial,cash,halted,focus,debt,false);}
        Wallet(long initial,long cash,boolean halted,String focus){this(initial,cash,halted,focus,0,false);}
    }
    record Basket(UUID id,String strategy,LocalDate expiry,long locked,long entryNet,Long marginRequired,Long currentMargin,Instant marginChecked,Long highWater,
                  String underlying,String settlementKind,boolean rolled,Instant createdAt,String exitProfile) {
        Basket(UUID id,String strategy,LocalDate expiry,long locked,long entryNet,Long marginRequired,Long currentMargin,Instant marginChecked,Long highWater,
               String underlying,String settlementKind,boolean rolled,Instant createdAt){
            this(id,strategy,expiry,locked,entryNet,marginRequired,currentMargin,marginChecked,highWater,underlying,settlementKind,rolled,createdAt,null);
        }
        Basket(UUID id,String strategy,LocalDate expiry,long locked,long entryNet,Long marginRequired,Long currentMargin,Instant marginChecked,Long highWater){
            this(id,strategy,expiry,locked,entryNet,marginRequired,currentMargin,marginChecked,highWater,FnoLongOptionCrossoverV1.UNDERLYING,"CASH",false,null);
        }
        Basket(UUID id,String strategy,LocalDate expiry,long locked,long entryNet,Long marginRequired,Long currentMargin,Instant marginChecked,Long highWater,
               String underlying,String settlementKind){
            this(id,strategy,expiry,locked,entryNet,marginRequired,currentMargin,marginChecked,highWater,underlying,settlementKind,false,null);
        }
        boolean physical(){return "PHYSICAL".equals(settlementKind);}
    }
    record Holding(String key,String type,BigDecimal strike,int quantity,LocalDate expiry) {}
    record Quoted(FnoBasketPayoff.Leg leg,Instant exchange,Instant observed,LocalDate expiry) {}
    record Settled(Holding holding,BigDecimal price) {}
    record SettlementMark(BigDecimal price,String sourceKind) {}
    record Signal(String strategy,Instant bar,BigDecimal anchor,String underlying,String regime) {
        Signal(String strategy,Instant bar,BigDecimal anchor){this(strategy,bar,anchor,FnoLongOptionCrossoverV1.UNDERLYING,null);}
        Signal(String strategy,Instant bar,BigDecimal anchor,String underlying){this(strategy,bar,anchor,underlying,null);}
        /** NIFTY keeps the bare strategy id so existing journals and tests are unchanged. */
        String key(){return key(underlying,strategy);}
        static String key(String underlying,String strategy){
            return underlying==null||FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?strategy:underlying+"/"+strategy;
        }
    }
    /** Extra listed option underlyings for regime baskets (comma separated Upstox keys); NIFTY is always included. */
    @Value("${app.mind.fno-basket-paper.underlyings:}")
    private String extraUnderlyings="";
    static List<String> parseUnderlyings(String raw){
        if(raw==null||raw.isBlank())return List.of();
        var out=new LinkedHashSet<String>();
        for(var part:raw.split(",")){
            var key=part.strip();
            if(key.isEmpty()||FnoLongOptionCrossoverV1.UNDERLYING.equals(key))continue;
            if(!key.matches("(NSE|BSE)_INDEX\\|[A-Za-z0-9 ._-]{1,80}|(NSE|BSE)_EQ\\|[A-Z0-9]{12}"))continue;
            out.add(key);
            if(out.size()>=8)break;
        }
        return List.copyOf(out);
    }
    static boolean stockUnderlying(String key){return key!=null&&(key.startsWith("NSE_EQ|")||key.startsWith("BSE_EQ|"));}
    // NIFTY keeps calling the original discovery methods (and their existing gates/caches).
    private CustomerPaperFnoMarketController.Expiries expiriesFor(String underlying){
        return FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?discovery.internalExpiries():discovery.internalExpiries(underlying);
    }
    private CustomerPaperFnoMarketController.Market paperMarketFor(String underlying,LocalDate expiry){
        return FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?discovery.internalPaperMarket(expiry):discovery.internalPaperMarket(underlying,expiry);
    }

    public MindOptionBasketService(JdbcClient jdbc,CustomerFnoDiscoveryController discovery,
            UpstoxFnoV3LiveFeedService feed,MarketSessionCalendar calendar,
            CustomerMindFnoResearchController research,Clock clock,
            @Value("${app.mind.fno-basket-paper.enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.discovery=discovery;this.feed=feed;this.calendar=calendar;
        this.research=research;this.clock=clock;this.enabled=enabled;
    }
    private MindOptionMarginService margins;
    private MindOptionOwnedEquity ownedEquity;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setOwnedEquity(MindOptionOwnedEquity service){this.ownedEquity=service;}
    private in.aitradingsystem.provider.trendlyne.TrendlyneStockSnapshotService trendlyne;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setTrendlyne(in.aitradingsystem.provider.trendlyne.TrendlyneStockSnapshotService service){this.trendlyne=service;}
    /** Stored Trendlyne evidence only (a DB read); never an API call from the PAPER worker. */
    private MindOptionTrendlyneGate.Decision trendlyneDecision(String strategy,String underlying,String symbol,String focus){
        boolean stock=stockUnderlying(underlying);
        if(!stock)return MindOptionTrendlyneGate.decide(strategy,false,null);
        var code=in.aitradingsystem.provider.trendlyne.TrendlyneStockSnapshotService.code(symbol);
        if(trendlyne==null||code==null)return MindOptionTrendlyneGate.decide(strategy,true,null);
        try{
            var snapshot=trendlyne.snapshots(List.of(code)).get(code);
            var horizon="SWING".equals(focus)?in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Horizon.SWING
                :in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict.Horizon.INTRADAY;
            return MindOptionTrendlyneGate.decide(strategy,true,trendlyne.verdict(horizon,snapshot));
        }catch(RuntimeException unavailable){return MindOptionTrendlyneGate.decide(strategy,true,null);}
    }
    @Value("${app.mind.fno-rolling.enabled:false}")
    private boolean rollingEnabled;
    @Value("${app.mind.fno-adjustments.enabled:false}")
    private boolean adjustmentsEnabled;
    @Value("${app.mind.fno-adjustments.brokerage-per-order-paise:2000}")
    private long brokeragePerOrderPaise;
    @Value("${app.mind.fno-intelligence.enabled:true}")
    private boolean intelligenceEnabled;
    private FnoIvRankResearchService ivRank;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setIvRank(FnoIvRankResearchService service){this.ivRank=service;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setMargins(MindOptionMarginService margins){this.margins=margins;}
    private boolean marginEnabled(){return margins!=null&&margins.enabled();}
    static boolean crossExpiry(String strategy){return List.of("strategy.STR-199","strategy.STR-200","experimental.PUT_DIAGONAL").contains(strategy);}
    static boolean marginStrategy(String strategy){return crossExpiry(strategy)||List.of("strategy.STR-188","strategy.STR-189","strategy.STR-190","strategy.STR-194","strategy.STR-195").contains(strategy);}
    @Value("${minttick.owner-feed.user-id:}")
    private String forwardOwner="";
    @Value("${app.mind.option-intraday-forward.enabled:true}")
    private boolean forwardEnabled=true;
    @Value("${app.mind.option-positional-forward.enabled:true}")
    private boolean positionalForwardEnabled=true;
    String forwardEngine(UUID owner,UUID room){
        if(owner==null||!owner.toString().equalsIgnoreCase(forwardOwner))return null;
        String focus=jdbc.sql("""
            SELECT focus FROM customer_trading_room WHERE id=:room AND user_id=:owner
              AND mode='PAPER' AND status='PAPER_FUNDED' AND market_scope='FNO'
              AND archived_at IS NULL
              AND (((mind_engine='OPTIONS_INTRADAY' OR (mind_engine IS NULL AND name='Mind Auto · F&O Intraday')) AND focus='INTRADAY')
                OR ((mind_engine='OPTIONS_POSITIONAL' OR (mind_engine IS NULL AND name='Mind Auto · F&O Positional')) AND focus='SWING'))
            """).param("room",room).param("owner",owner).query(String.class).optional().orElse(null);
        if("INTRADAY".equals(focus)&&forwardEnabled)return "OPTIONS_INTRADAY";
        if("SWING".equals(focus)&&positionalForwardEnabled)return "OPTIONS_POSITIONAL";
        return null;
    }
    boolean forwardRoom(UUID owner,UUID room){return forwardEngine(owner,room)!=null;}
    boolean handles(UUID owner,UUID room) {
        return forwardRoom(owner,room) || enabled || hasOpen(owner,room);
    }
    boolean hasOpen(UUID owner,UUID room) {
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND closed_at IS NULL)
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
    }
    @Transactional
    public CustomerMindFnoPaperCycleService.CycleResult run(UUID owner,UUID room,Instant lease) {
        Instant now=clock.instant();
        var wallet=jdbc.sql("""
            SELECT a.initial_cash_paise,a.available_cash_paise,a.halted,r.focus,a.option_debt_paise,TRUE
            FROM customer_paper_account a JOIN customer_trading_room r ON r.id=a.room_id AND r.user_id=a.user_id
            WHERE a.room_id=:room AND a.user_id=:owner AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
              AND r.market_scope='FNO' AND r.focus IN ('INTRADAY','SWING') AND r.archived_at IS NULL
            FOR UPDATE OF a
            """).param("room",room).param("owner",owner).query((rs,i)->new Wallet(rs.getLong(1),rs.getLong(2),rs.getBoolean(3),rs.getString(4),rs.getLong(5),rs.getBoolean(6))).optional();
        if(wallet.isEmpty()||lease==null)return result(now,room,"BLOCKED","BASKET_ROOM_OR_LEASE_REQUIRED",null,null,null,null);
        var entryPause=jdbc.sql("""
            SELECT entries_paused FROM mind_fno_paper_automation WHERE room_id=:room AND user_id=:owner
            AND enabled=TRUE AND lease_until=:lease AND lease_until>clock_timestamp() FOR UPDATE
            """).param("room",room).param("owner",owner).param("lease",java.sql.Timestamp.from(lease)).query(Boolean.class).optional();
        if(entryPause.isEmpty())return result(now,room,"BLOCKED","BASKET_LEASE_OR_SESSION_INVALID",null,null,null,null);
        var open=jdbc.sql("""
            SELECT id,strategy_id,expiry,locked_paise,entry_flow_paise-entry_fees_paise+adjustment_flow_paise-adjustment_fees_paise,margin_required_paise,COALESCE(margin_current_required_paise,margin_required_paise),COALESCE(margin_checked_at,margin_observed_at),high_water_pnl_paise,
              underlying_key,settlement_kind,rolled_from IS NOT NULL,created_at,exit_profile
            FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND closed_at IS NULL
            ORDER BY expiry,created_at,id FOR UPDATE
            """).param("room",room).param("owner",owner).query((rs,i)->new Basket(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,LocalDate.class),rs.getLong(4),rs.getLong(5),(Long)rs.getObject(6),(Long)rs.getObject(7),rs.getTimestamp(8)==null?null:rs.getTimestamp(8).toInstant(),(Long)rs.getObject(9),
                rs.getString(10),rs.getString(11),rs.getBoolean(12),rs.getTimestamp(13).toInstant(),rs.getString(14))).list();
        CustomerMindFnoPaperCycleService.CycleResult hold=null,unhealthy=null;
        long locked=0;
        // Defensive exits always precede entries; a bad quote on one strategy must
        // not prevent another from closing. One ledger mutation per leased cycle.
        for(var b:open){
            locked=Math.addExact(locked,b.locked());
            var outcome=closeIfNeeded(owner,room,wallet.get(),b,now,lease,entryPause.get());
            recordMonitoring(b.id(),outcome);
            if(!"NONE".equals(outcome.action()))return outcome;
            if("BASKET_TARGET_STOP_NOT_REACHED".equals(outcome.reasonCode()))hold=outcome;
            else unhealthy=outcome;
        }
        if(unhealthy!=null)return unhealthy;
        if(!calendar.isInsideFnoSession(now))return result(now,room,"NO_TRADE","BASKET_SESSION_CLOSED",null,null,null,null);
        String forwardEngine=forwardEngine(owner,room);
        boolean forward=forwardEngine!=null;
        if(entryPause.get()||(!enabled&&!forward)||wallet.get().halted()||wallet.get().debt()>0)return result(now,room,"NO_TRADE","BASKET_ENTRY_DISABLED_OR_PAUSED",null,null,null,null);
        if(!now.atZone(IST).toLocalTime().isBefore(LocalTime.of(14,55)))return result(now,room,"NO_TRADE","BASKET_ENTRY_CUTOFF",null,null,null,null);
        boolean single=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_paper_fno_position WHERE room_id=:room AND user_id=:owner AND quantity>0)
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
        if(single)return result(now,room,"HOLD","SINGLE_OPTION_POSITION_EXISTS",null,null,null,null);
        if(forward)return forwardEntry(owner,room,lease,now,wallet.get(),open,locked,forwardEngine);
        // Pending one-time expiry rolls come first; they still pass every entry gate below.
        List<Signal> rolls=rollingEnabled?jdbc.sql("""
            SELECT strategy_id,created_at,underlying_key FROM mind_option_roll_intent
            WHERE room_id=:room AND user_id=:owner AND consumed_at IS NULL AND expires_at>:now ORDER BY created_at,id LIMIT 4
            """).param("room",room).param("owner",owner).param("now",java.sql.Timestamp.from(now))
            .query((rs,i)->new Signal(rs.getString(1),rs.getTimestamp(2).toInstant(),null,rs.getString(3),"EXPIRY_ROLL")).list():List.of();
        var candidates=new ArrayList<Signal>(rolls);
        candidates.addAll(signals(now));
        if(candidates.isEmpty())return hold!=null?hold:result(now,room,"NO_TRADE","BASKET_NO_VERIFIED_REGIME_SIGNAL",null,null,null,null);
        Set<String> unavailable=new HashSet<>();
        open.forEach(b->unavailable.add(Signal.key(b.underlying(),b.strategy())));
        // Each underlying's regime has its own bar; skip any strategy already traded on that exact signal.
        for(var bar:candidates.stream().map(Signal::bar).distinct().toList())
            unavailable.addAll(jdbc.sql("""
                SELECT underlying_key,strategy_id FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND signal_at=:bar
                """).param("room",room).param("owner",owner).param("bar",java.sql.Timestamp.from(bar))
                .query((rs,i)->Signal.key(rs.getString(1),rs.getString(2))).list());
        FnoIvRankResearchService.IvContext ivContext=null;
        Map<String,Integer> priorities=Map.of();
        if(intelligenceEnabled){
            var at=clock.instant();
            if(ivRank!=null){
                var context=ivRank.context(at);
                if(context!=null&&context.asOf()!=null&&!context.asOf().isAfter(at)&&!context.asOf().isBefore(at.minusSeconds(180)))
                    ivContext=context;
            }
            var history=performancePriorities(owner,room,at);
            var scores=new HashMap<String,Integer>();
            for(var candidate:candidates){
                // The verified STR-201 IV rank is NIFTY's; other underlyings get no IV-rank context.
                var context=FnoLongOptionCrossoverV1.UNDERLYING.equals(candidate.underlying())?ivContext:null;
                int score=MindOptionIntelligence.scoreContext(candidate.strategy(),context);
                scores.put(candidate.key(),score==0?0:Math.max(1,score+history.getOrDefault(candidate.strategy(),0)));
            }
            priorities=Map.copyOf(scores);
        }
        var pendingRoll=rolls.stream().filter(r->!unavailable.contains(r.key())).findFirst();
        var signal=pendingRoll.isPresent()?pendingRoll.get():intelligenceEnabled?rankedCandidate(candidates,unavailable,priorities,clock.instant())
            :nextCandidate(candidates,unavailable,clock.instant());
        if(signal==null)return hold!=null?hold:result(now,room,"NO_TRADE",
            intelligenceEnabled&&candidates.stream().anyMatch(c->!unavailable.contains(c.key()))?
                "OPTIONS_INTELLIGENCE_NO_ELIGIBLE_STRATEGY":"BASKET_SIGNAL_ALREADY_TRADED",null,null,null,null);
        return enter(owner,room,lease,now,wallet.get(),open,locked,signal,priorities,ivContext,null,0);
    }

    private record LearningKey(String strategy,String regime,String profile,String underlying,String tenor){}
    private record LearningCache(UUID owner,Instant asOf,Map<LearningKey,Integer> bonuses){}
    private final Map<UUID,LearningCache> learningCache=new java.util.concurrent.ConcurrentHashMap<>();
    private Map<LearningKey,Integer> forwardLearning(UUID owner,UUID room,Instant now){
        var cached=learningCache.get(room);
        if(cached!=null&&cached.owner().equals(owner)&&!now.isBefore(cached.asOf())&&now.isBefore(cached.asOf().plusSeconds(120)))return cached.bonuses();
        var outcomes=jdbc.sql("""
            SELECT b.strategy_id,b.entry_regime,b.exit_profile,b.realized_pnl_paise,b.locked_paise,b.closed_at,
                   b.underlying_key,b.expiry,b.created_at
            FROM mind_option_paper_basket b
            WHERE b.room_id=:room AND b.user_id=:owner AND b.exit_profile IS NOT NULL AND b.closed_at<=:now
              AND b.realized_pnl_paise IS NOT NULL AND b.locked_paise>0
              AND NOT (b.created_at>=:badFrom AND b.created_at<:badUntil)
              AND b.strategy_id NOT IN ('strategy.STR-187','strategy.STR-188','strategy.STR-189')
              AND EXISTS (SELECT 1 FROM mind_fno_paper_cycle_event c WHERE c.room_id=b.room_id
                AND c.user_id=b.user_id AND c.fill_id=b.id AND c.action='ENTER' AND c.status='FILLED_RECONCILED' AND c.created_at<=:now)
              AND EXISTS (SELECT 1 FROM mind_fno_paper_cycle_event c WHERE c.room_id=b.room_id
                AND c.user_id=b.user_id AND c.fill_id=b.id AND c.action='EXIT' AND c.status='FILLED_RECONCILED' AND c.created_at<=:now)
            ORDER BY b.closed_at DESC,b.id DESC LIMIT 5000
            """).param("badFrom",java.sql.Timestamp.from(MindOptionOutcomeGate.UNRELIABLE_FROM))
            .param("badUntil",java.sql.Timestamp.from(MindOptionOutcomeGate.UNRELIABLE_UNTIL)).param("room",room).param("owner",owner).param("now",java.sql.Timestamp.from(now))
            .query((rs,j)->new MindOptionForwardLearning.ExpiryOutcome(rs.getString(7),rs.getObject(8,LocalDate.class),rs.getTimestamp(9).toInstant(),
                new MindOptionForwardLearning.Outcome(rs.getString(1),rs.getString(2),rs.getString(3),
                    rs.getLong(4),rs.getLong(5),rs.getTimestamp(6).toInstant()))).list();
        var bonuses=new HashMap<LearningKey,Integer>();
        for(var group:MindOptionForwardLearning.summarizeByExpiry(outcomes)){
            var evidence=group.evidence();
            int score=MindOptionForwardLearning.priorityAdjustment(evidence);
            if(score!=0)bonuses.put(new LearningKey(evidence.strategyId(),evidence.regime(),evidence.exitProfile(),group.underlying(),group.tenor()),score);
        }
        var immutable=Map.copyOf(bonuses);
        learningCache.put(room,new LearningCache(owner,now,immutable));
        return immutable;
    }
    private static int learningBonus(Map<LearningKey,Integer> scores,ForwardOpportunity opportunity){
        String regime=opportunity.reason().split(" \\| ",2)[0];
        var dates=MindOptionForwardPlan.expiries(opportunity.plan());
        if(dates.isEmpty())return 0;
        var tenor=MindOptionForwardLearning.tenor(dates.getFirst(),opportunity.evaluated());
        if(tenor==null)return 0;
        return scores.getOrDefault(new LearningKey(opportunity.strategy(),regime,
            MindOptionExitPolicy.choose(opportunity.strategy(),regime,"OPTIONS_INTRADAY".equals(opportunity.engine())).snapshot(),opportunity.underlying(),tenor),0);
    }
    private record ForwardRoll(UUID from,String strategy,String underlying,LocalDate expiry,Instant created,Instant expires){}
    private record ForwardOpportunity(String engine,Instant cycle,Instant evaluated,Instant bar,String underlying,String strategy,
                                      com.fasterxml.jackson.databind.JsonNode plan,String reason,boolean retried){}
    /** Rejections caused only by a moving or momentarily missing quote. While the opportunity is still
     * inside its freshness window every entry gate is simply run again; no gate is relaxed. Reasons that
     * call the broker margin API, and every risk, event or duplicate rejection, stay final. */
    static final Set<String> RETRYABLE_ENTRY_REASONS=Set.of("OPTIONS_ENTRY_QUOTE_CHANGED","BASKET_LEG_QUOTE_UNAVAILABLE",
        "BASKET_LEG_NOT_ELIGIBLE","BASKET_QUOTES_OR_SIGNAL_STALE","BASKET_MARKET_UNAVAILABLE","BASKET_FAR_MARKET_UNAVAILABLE",
        "MIND_EXACT_CONTRACTS_UNAVAILABLE","OPTIONS_LEG_LIQUIDITY_UNAVAILABLE","OPTIONS_INSUFFICIENT_QUOTE_DEPTH",
        "OPTIONS_LEG_GREEKS_UNAVAILABLE","OPTIONS_TRADING_COST_TOO_HIGH");
    static final Duration ENTRY_RETRY_DELAY=Duration.ofSeconds(4);
    record ForwardKey(Instant cycle,String symbol,String strategy,boolean retried){}
    private boolean forwardFresh(ForwardOpportunity opportunity){
        return opportunity==null||("OPTIONS_POSITIONAL".equals(opportunity.engine())
            ?MindOptionForwardPlan.positionalFresh(opportunity.evaluated(),opportunity.bar(),clock.instant(),calendar)
            :MindOptionForwardPlan.fresh(opportunity.evaluated(),opportunity.bar(),clock.instant()));
    }
    private List<ForwardRoll> forwardRolls(UUID owner,UUID room,Instant now){
        return jdbc.sql("""
            SELECT r.from_basket,r.strategy_id,r.underlying_key,b.expiry,r.created_at,r.expires_at
            FROM mind_option_roll_intent r JOIN mind_option_paper_basket b ON b.id=r.from_basket
            WHERE r.room_id=:room AND r.user_id=:owner AND r.consumed_at IS NULL AND r.expires_at>:now
              AND b.closed_at IS NOT NULL AND b.room_id=r.room_id AND b.user_id=r.user_id
            ORDER BY r.created_at,r.id LIMIT 16
            """).param("room",room).param("owner",owner).param("now",java.sql.Timestamp.from(now))
            .query((rs,i)->new ForwardRoll(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getObject(4,LocalDate.class),
                rs.getTimestamp(5).toInstant(),rs.getTimestamp(6).toInstant())).list();
    }
    /** Fresh, latest opportunities that are untried, or whose last attempt failed only on a quote. */
    private static List<ForwardOpportunity> forwardOpportunities(JdbcClient jdbc,UUID room,String engine,Instant now){
        return jdbc.sql("""
            SELECT o.cycle_at,o.evaluated_at,o.bar_at,o.symbol,o.strategy,o.option_plan::text,o.reason,a.room_id IS NOT NULL
            FROM mind_engine_observation o
            LEFT JOIN mind_option_forward_attempt a ON a.room_id=:room
              AND a.engine=o.engine AND a.cycle_at=o.cycle_at AND a.symbol=o.symbol AND a.strategy=o.strategy
            WHERE o.engine=:engine AND o.status='RESEARCH_CANDIDATE'
              AND o.option_plan IS NOT NULL AND o.evaluated_at BETWEEN :start AND :now
              AND NOT EXISTS(SELECT 1 FROM mind_engine_observation n
                  WHERE n.engine=o.engine AND n.symbol=o.symbol AND n.strategy=o.strategy AND n.evaluated_at>o.evaluated_at)
              AND (a.room_id IS NULL OR (a.basket_id IS NULL AND a.reason IN (:retryable) AND a.attempted_at<=:retryBefore))
            ORDER BY a.attempted_at NULLS FIRST,o.evaluated_at,o.symbol,o.strategy LIMIT 32
            """).param("start",java.sql.Timestamp.from(now.minusSeconds(90))).param("now",java.sql.Timestamp.from(now))
            .param("retryBefore",java.sql.Timestamp.from(now.minus(ENTRY_RETRY_DELAY))).param("retryable",RETRYABLE_ENTRY_REASONS)
            .param("room",room).param("engine",engine).query((rs,i)->new ForwardOpportunity(engine,rs.getTimestamp(1).toInstant(),
                rs.getTimestamp(2).toInstant(),rs.getTimestamp(3)==null?null:rs.getTimestamp(3).toInstant(),
                rs.getString(4),rs.getString(5),MindOptionForwardPlan.parse(rs.getString(6)),rs.getString(7),rs.getBoolean(8))).list();
    }
    static List<ForwardKey> forwardKeys(JdbcClient jdbc,UUID room,String engine,Instant now){
        return forwardOpportunities(jdbc,room,engine,now).stream()
            .map(o->new ForwardKey(o.cycle(),o.underlying(),o.strategy(),o.retried())).toList();
    }
    /** One receipt per opportunity: a retry updates its own unfilled receipt and can never replace a fill. */
    static int recordForwardAttempt(JdbcClient jdbc,UUID room,UUID owner,String engine,ForwardKey key,Instant at,
            String status,String reason,UUID basket){
        return jdbc.sql("""
            INSERT INTO mind_option_forward_attempt(room_id,user_id,engine,cycle_at,symbol,strategy,attempted_at,status,reason,basket_id)
            VALUES(:room,:owner,:engine,:cycle,:symbol,:strategy,:at,:status,:reason,:basket)
            ON CONFLICT (room_id,engine,cycle_at,symbol,strategy) DO UPDATE SET attempted_at=EXCLUDED.attempted_at,
              status=EXCLUDED.status,reason=EXCLUDED.reason,basket_id=EXCLUDED.basket_id
            WHERE mind_option_forward_attempt.basket_id IS NULL
            """).param("room",room).param("owner",owner).param("engine",engine).param("cycle",java.sql.Timestamp.from(key.cycle()))
            .param("symbol",key.symbol()).param("strategy",key.strategy()).param("at",java.sql.Timestamp.from(at))
            .param("status",status).param("reason",reason).param("basket",basket,java.sql.Types.OTHER).update();
    }
    private static boolean matchesRoll(ForwardRoll r,ForwardOpportunity o,Instant now){
        return r.strategy().equals(o.strategy())&&r.underlying().equals(o.underlying())
            &&MindOptionRolling.forwardCandidate(r.expiry(),r.created(),r.expires(),o.evaluated(),now,MindOptionForwardPlan.expiries(o.plan()));
    }
    private CustomerMindFnoPaperCycleService.CycleResult forwardEntry(UUID owner,UUID room,Instant lease,
            Instant now,Wallet wallet,List<Basket> open,long locked,String engine){
        // Expired opportunities are durable missed decisions, not hypothetical fills.
        // Bound maintenance per cycle so it cannot hold the wallet for unbounded history.
        jdbc.sql("""
            INSERT INTO mind_option_forward_attempt(room_id,user_id,engine,cycle_at,symbol,strategy,attempted_at,status,reason)
            SELECT :room,:owner,o.engine,o.cycle_at,o.symbol,o.strategy,:now,'MISSED','NO_EXECUTION_ATTEMPT_BEFORE_EXPIRY'
            FROM mind_engine_observation o
            WHERE o.engine=:engine AND o.status='RESEARCH_CANDIDATE' AND o.option_plan IS NOT NULL
              AND o.evaluated_at>=:history AND o.evaluated_at<=:expired
              AND NOT EXISTS(SELECT 1 FROM mind_option_forward_attempt a WHERE a.room_id=:room
                  AND a.engine=o.engine AND a.cycle_at=o.cycle_at AND a.symbol=o.symbol AND a.strategy=o.strategy)
            ORDER BY o.evaluated_at DESC LIMIT 100 ON CONFLICT DO NOTHING
            """).param("room",room).param("owner",owner).param("engine",engine).param("now",java.sql.Timestamp.from(now))
            .param("history",java.sql.Timestamp.from(now.minus(Duration.ofDays(7))))
            .param("expired",java.sql.Timestamp.from(now.minusSeconds(90))).update();
        // The persisted latest independent research decision is the only entry source here.
        var found=forwardOpportunities(jdbc,room,engine,now);
        // New opportunities first; retry a quote-only rejection when nothing new is waiting.
        var untried=found.stream().filter(p->!p.retried()).toList();
        var rows=untried.isEmpty()?found.stream().limit(1).toList():untried;
        if(rows.isEmpty())return result(now,room,"NO_TRADE","MIND_NO_FRESH_UNATTEMPTED_OPPORTUNITY",null,null,null,null);
        var learning=forwardLearning(owner,room,now);
        var rolls=rollingEnabled&&"OPTIONS_POSITIONAL".equals(engine)?forwardRolls(owner,room,now):List.<ForwardRoll>of();
        var rollCandidate=rows.stream().filter(o->rolls.stream().anyMatch(r->matchesRoll(r,o,now))).findFirst();
        // One in three cycles preserves the original chronological exploration.
        // Priority only orders candidates; MindOptionOutcomeGate decides if a losing one may trade.
        var o=rollCandidate.isPresent()?rollCandidate.get():Math.floorMod(Math.floorDiv(now.getEpochSecond(),2),3)==0?rows.getFirst():
            rows.stream().max(Comparator.comparingInt((ForwardOpportunity p)->learningBonus(learning,p))
                .thenComparing(ForwardOpportunity::evaluated,Comparator.reverseOrder())
                .thenComparing(ForwardOpportunity::strategy,Comparator.reverseOrder())).orElseThrow();
        var roll=rolls.stream().filter(r->matchesRoll(r,o,now)).findFirst().orElse(null);
        int bonus=learningBonus(learning,o);
        var signal=new Signal(o.strategy(),roll==null?o.bar():roll.created(),MindOptionForwardPlan.anchor(o.plan()),o.underlying(),
            o.reason().split(" \\| ",2)[0]);
        CustomerMindFnoPaperCycleService.CycleResult outcome;
        // An expiry roll continues an existing position; everything else must pass its own track record.
        String learned=roll!=null?null:MindOptionOutcomeGate.verdict(jdbc,owner,room,o.strategy(),o.underlying(),signal.regime(),now);
        boolean used=open.stream().anyMatch(b->b.strategy().equals(o.strategy())&&b.underlying().equals(o.underlying()));
        if(!forwardFresh(o))outcome=result(now,room,"BLOCKED","MIND_OPPORTUNITY_EXPIRED",o.strategy(),null,null,null);
        else if(used)outcome=result(now,room,"NO_TRADE","MIND_STRATEGY_ALREADY_OPEN",o.strategy(),null,null,null);
        else if(learned!=null)outcome=result(now,room,"NO_TRADE",learned,o.strategy(),null,null,null);
        else if(roll==null&&"OPTIONS_POSITIONAL".equals(engine)&&jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner
                AND underlying_key=:symbol AND strategy_id=:strategy AND signal_at=:bar)
            """).param("room",room).param("owner",owner).param("symbol",o.underlying())
            .param("strategy",o.strategy()).param("bar",java.sql.Timestamp.from(o.bar())).query(Boolean.class).single())
            outcome=result(now,room,"NO_TRADE","BASKET_SIGNAL_ALREADY_TRADED",o.strategy(),null,null,null);
        else if(signal.anchor()==null)outcome=result(now,room,"BLOCKED","MIND_EXACT_CONTRACTS_UNAVAILABLE",o.strategy(),null,null,null);
        else {
            var context=FnoLongOptionCrossoverV1.UNDERLYING.equals(o.underlying())&&ivRank!=null?ivRank.context(clock.instant()):null;
            int score=Math.max(1,Math.min(100,MindOptionIntelligence.scoreContext(o.strategy(),context)+bonus));
            outcome=enter(owner,room,lease,now,wallet,open,locked,signal,Map.of(signal.key(),score),context,o,bonus);
            if(roll!=null&&outcome.fillId()!=null&&"FILLED_PENDING_AUDIT".equals(outcome.status())&&"ENTER".equals(outcome.action())){
                var at=clock.instant();
                if(!at.isBefore(roll.expires()))throw new IllegalStateException("BASKET_ROLL_INTENT_EXPIRED");
                if(jdbc.sql("""
                    UPDATE mind_option_roll_intent SET consumed_basket=:basket,consumed_at=:at
                    WHERE from_basket=:from AND room_id=:room AND user_id=:owner AND consumed_at IS NULL AND expires_at>:at
                    """).param("basket",outcome.fillId()).param("at",java.sql.Timestamp.from(at)).param("from",roll.from())
                    .param("room",room).param("owner",owner).update()!=1)throw new IllegalStateException("BASKET_ROLL_INTENT_MISSING");
                if(jdbc.sql("UPDATE mind_option_paper_basket SET rolled_from=:from WHERE id=:id AND rolled_from IS NULL")
                    .param("from",roll.from()).param("id",outcome.fillId()).update()!=1)throw new IllegalStateException("BASKET_ROLL_LINK_FAILED");
                outcome=result(now,room,outcome.status(),"BASKET_EXPIRY_ROLL_ENTRY","ENTER",o.strategy(),outcome.fillId(),0L,outcome.walletCashAfterPaise());
            }
        }
        // Fill, wallet mutation and this link commit together under the existing room lease/transaction.
        if(recordForwardAttempt(jdbc,room,owner,engine,new ForwardKey(o.cycle(),o.underlying(),o.strategy(),o.retried()),
                clock.instant(),outcome.status(),outcome.reasonCode(),outcome.fillId())!=1)
            throw new IllegalStateException("MIND_FORWARD_RECEIPT_CONFLICT");
        return outcome;
    }

    private CustomerMindFnoPaperCycleService.CycleResult enter(UUID owner,UUID room,Instant lease,Instant now,
            Wallet wallet,List<Basket> open,long locked,Signal signal,Map<String,Integer> priorities,
            FnoIvRankResearchService.IvContext ivContext,ForwardOpportunity opportunity,int learningBonus){
        LocalDate today=now.atZone(IST).toLocalDate();
        String underlying=signal.underlying();
        boolean stock=stockUnderlying(underlying);
        boolean overlay=MindOptionStrategyResearch.CONTEXT.contains(signal.strategy()),eventTrade=MindOptionEventForward.ID.equals(signal.strategy());
        if(overlay&&(opportunity==null||ownedEquity==null||!MindOptionOwnedEquity.eligible(signal.strategy(),underlying.startsWith("NSE_EQ|"),"SWING".equals(wallet.focus()),signal.regime())))
            return result(now,room,"BLOCKED","OWNED_EQUITY_POSITIONAL_CONTEXT_REQUIRED",signal.strategy(),null,null,null);
        if(eventTrade&&(opportunity==null||!"SWING".equals(wallet.focus())))
            return result(now,room,"BLOCKED","VOL_CRUSH_POSITIONAL_CONTEXT_REQUIRED",signal.strategy(),null,null,null);
        if(stock&&"strategy.STR-190".equals(signal.strategy()))return result(now,room,"BLOCKED","STOCK_PHYSICAL_DELIVERY_CONTEXT_REQUIRED",signal.strategy(),null,null,null);
        String eventStrategy=MindOptionIvRankExecution.HIGH.equals(signal.regime())?"strategy.STR-196":signal.strategy();
        var listing=expiriesFor(underlying);
        if(listing==null||!"VERIFIED".equals(listing.status())||listing.expiries()==null)
            return result(now,room,"BLOCKED","BASKET_EXPIRIES_UNAVAILABLE",signal.strategy(),null,null,null);
        boolean cross=crossExpiry(signal.strategy());
        var exactExpiries=opportunity==null?List.<LocalDate>of():MindOptionForwardPlan.expiries(opportunity.plan());
        if(opportunity!=null&&(exactExpiries.size()!=(cross?2:1)||!listing.expiries().containsAll(exactExpiries)))
            return result(now,room,"NO_TRADE","MIND_EXACT_EXPIRIES_UNAVAILABLE",signal.strategy(),null,null,null);
        var expiry=listing.expiries().stream().filter(Objects::nonNull)
            .filter(d->opportunity==null||d.equals(exactExpiries.getFirst()))
            // Stock options settle physically: enter only with at least two days left so the position is closed before expiry day.
            .filter(d->!d.isBefore(today.plusDays(Math.max(stock?2:0,"SWING".equals(wallet.focus())?3:cross?1:0)))&&!d.isAfter(today.plusDays(45))).min(LocalDate::compareTo);
        if(expiry.isEmpty())return result(now,room,"BLOCKED","BASKET_EXPIRY_UNAVAILABLE",signal.strategy(),null,null,null);
        var events=MindOptionEventGate.load(jdbc,now,45);
        var prospectiveEvent=eventTrade?MindOptionEventForward.select(underlying,false,expiry.get(),now,ivContext,events,calendar):null;
        if(eventTrade&&(!MindOptionEventForward.same(opportunity.plan(),prospectiveEvent)||MindOptionEventForward.alreadyTraded(jdbc,room,prospectiveEvent.id())))
            return result(now,room,"NO_TRADE","VOL_CRUSH_EVENT_UNAVAILABLE_OR_ALREADY_TRADED",signal.strategy(),null,null,null);
        var event=MindOptionEventGate.blocking(eventStrategy,underlying,today,expiry.get(),events);
        if(event!=null)return result(now,room,"NO_TRADE","OPTIONS_EVENT_RISK_WINDOW",signal.strategy(),null,null,null);
        var market=paperMarketFor(underlying,expiry.get());
        if(market==null||!underlying.equals(market.underlyingKey())||!expiry.get().equals(market.expiry())
                ||!market.displayRightsVerified()||!"FRESH_QUOTES".equals(market.status()))
            return result(now,room,"BLOCKED","BASKET_MARKET_UNAVAILABLE",signal.strategy(),null,null,null);
        // A roll re-centres on the current reference spot of the new expiry's chain.
        BigDecimal anchor=signal.anchor()!=null?signal.anchor():market.underlyingReferenceSpot();
        if(anchor==null||anchor.signum()<=0)return result(now,room,"BLOCKED","BASKET_ANCHOR_UNAVAILABLE",signal.strategy(),null,null,null);
        LocalDate farExpiry=expiry.get();
        CustomerPaperFnoMarketController.Market farMarket=null;
        List<FnoBasketPlan.Part> parts;
        if(cross){
            var later=listing.expiries().stream().filter(Objects::nonNull)
                .filter(d->d.isAfter(expiry.get())&&!d.isAfter(today.plusDays(45)))
                .filter(d->opportunity==null||d.equals(exactExpiries.getLast())).min(LocalDate::compareTo);
            if(later.isEmpty())return result(now,room,"BLOCKED","BASKET_FAR_EXPIRY_UNAVAILABLE",signal.strategy(),null,null,null);
            farExpiry=later.get();
            if(MindOptionEventGate.blocking(eventStrategy,underlying,today,farExpiry,events)!=null)
                return result(now,room,"NO_TRADE","OPTIONS_EVENT_RISK_WINDOW",signal.strategy(),null,null,null);
            var far=paperMarketFor(underlying,farExpiry);
            if(far==null||!market.underlyingKey().equals(far.underlyingKey())||!farExpiry.equals(far.expiry())
                ||!far.displayRightsVerified()||!"FRESH_QUOTES".equals(far.status()))
                return result(now,room,"BLOCKED","BASKET_FAR_MARKET_UNAVAILABLE",signal.strategy(),null,null,null);
            farMarket=far;
            parts=FnoBasketPlan.crossExpiry(signal.strategy(),market.strikes(),far.strikes(),anchor);
        }else parts=intelligenceEnabled?FnoBasketPlan.selectIntelligent(signal.strategy(),market.strikes(),anchor,clock.instant())
            :FnoBasketPlan.select(signal.strategy(),market.strikes(),anchor);
        if(opportunity!=null){
            parts=MindOptionForwardPlan.exactParts(opportunity.plan(),market,farMarket);
        }
        if(MindOptionIvRankExecution.ID.equals(signal.strategy())&&!Objects.equals(signal.regime(),MindOptionIvRankExecution.regime(ivContext,clock.instant())))
            return result(now,room,"NO_TRADE","OPTIONS_IV_REVERSAL_NOT_VERIFIED",signal.strategy(),null,null,null);
        if(eventTrade&&!MindOptionEventForward.shape(parts,market.underlyingReferenceSpot()))return result(now,room,"NO_TRADE","VOL_CRUSH_BOUNDED_STRUCTURE_REQUIRED",signal.strategy(),null,null,null);
        if(overlay&&!MindOptionOwnedEquity.shape(signal.strategy(),parts,anchor))return result(now,room,"NO_TRADE","OWNED_EQUITY_STRUCTURE_INVALID",signal.strategy(),null,null,null);
        if(parts.isEmpty())return result(now,room,"NO_TRADE",opportunity==null?"BASKET_STRIKES_UNAVAILABLE":"MIND_EXACT_CONTRACTS_UNAVAILABLE",signal.strategy(),null,null,null);
        if(intelligenceEnabled||opportunity!=null){
            Instant asOf=clock.instant();
            var context=FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?ivContext:null;
            var nearInt=MindOptionIntelligence.inspect(market,anchor,context,asOf);
            var farInt=farMarket==null?null:MindOptionIntelligence.inspect(farMarket,anchor,context,asOf);
            var qualified=MindOptionIntelligence.qualify(signal.strategy(),parts,asOf,nearInt,farInt);
            if(!qualified.eligible())return result(now,room,"NO_TRADE",qualified.reason(),signal.strategy(),null,null,null);
            if(adjustmentsEnabled&&!open.isEmpty()){
                // Portfolio hedge gate: do not stack directional exposure across baskets.
                int lotUnits=parts.getFirst().leg().lotSize();
                var roomDelta=roomDelta(open.stream().filter(b->underlying.equals(b.underlying())).toList());
                if(!MindOptionPositionManager.portfolioAllows(roomDelta,qualified.exposure().delta(),BigDecimal.valueOf(lotUnits)))
                    return result(now,room,"NO_TRADE",roomDelta==null?"OPTIONS_PORTFOLIO_DELTA_UNAVAILABLE":"OPTIONS_PORTFOLIO_DELTA_LIMIT",signal.strategy(),null,null,null);
            }
        }
        List<Quoted> quoted=new ArrayList<>();
        int lot=parts.getFirst().leg()==null?0:parts.getFirst().leg().lotSize();
        if(lot<=0||lot>10000)return result(now,room,"BLOCKED","BASKET_LOT_INVALID",signal.strategy(),null,null,null);
        for(var p:parts){
            var leg=p.leg();
            if(leg==null||leg.lotSize()!=lot||!leg.quoteFresh()||!leg.paperEligible())
                return result(now,room,"BLOCKED","BASKET_LEG_NOT_ELIGIBLE",signal.strategy(),null,null,null);
            var q=quote(new Holding(leg.instrumentKey(),leg.side(),p.strike(),p.lots()*lot,cross&&p.lots()>0?farExpiry:expiry.get()),true);
            if(q==null)return result(now,room,"BLOCKED","BASKET_LEG_QUOTE_UNAVAILABLE",signal.strategy(),null,null,null);
            // Greeks and depth were validated for this exact observation, not a
            // later quote with a different price or different displayed quantity.
            if((intelligenceEnabled||opportunity!=null)&&(!Objects.equals(q.exchange(),leg.exchangeAt())||!Objects.equals(q.observed(),leg.observedAt())
                    ||q.leg().bid().compareTo(leg.bid())!=0||q.leg().ask().compareTo(leg.ask())!=0))
                return result(now,room,"NO_TRADE","OPTIONS_ENTRY_QUOTE_CHANGED",signal.strategy(),null,null,null);
            quoted.add(q);
        }
        if(!coherent(quoted,clock.instant())||!entrySignalFresh(signal,opportunity))
            return result(now,room,"BLOCKED","BASKET_QUOTES_OR_SIGNAL_STALE",signal.strategy(),null,null,null);
        var legs=quoted.stream().map(Quoted::leg).toList();
        long risk; FnoBasketPayoff.Cash entry;
        MindOptionMarginService.Estimate margin=null;
        try {
            FnoBasketPayoff.validate(legs);
            entry=FnoBasketPayoff.cash(legs,false);
            if(marginStrategy(signal.strategy())){
                if(!marginEnabled())return result(now,room,"BLOCKED","BASKET_MARGIN_PAPER_DISABLED",signal.strategy(),null,null,null);
                var estimate=margins.estimate(owner,wallet.focus(),legs);
                if(estimate.isEmpty())return result(now,room,"BLOCKED","BASKET_BROKER_MARGIN_UNAVAILABLE",signal.strategy(),null,null,null);
                margin=estimate.get();risk=margin.reservePaise();
                if("strategy.STR-190".equals(signal.strategy()))
                    risk=Math.max(risk,FnoBasketPayoff.callRatioStressReserve(legs,market.underlyingReferenceSpot()));
                if(overlay)risk=Math.max(risk,MindOptionOwnedEquity.shortCallStress(legs,market.underlyingReferenceSpot(),lot));
                // Broker calculation may take seconds. Do not fill using stale quotes.
                if(!coherent(quoted,clock.instant())||!entrySignalFresh(signal,opportunity))
                    return result(now,room,"BLOCKED","BASKET_QUOTES_STALE_AFTER_MARGIN",signal.strategy(),null,null,null);
            }else risk=FnoBasketPayoff.maxLoss(legs);
            // Physically settled stock options also reserve part of any uncovered put delivery value.
            if(stock)risk=Math.max(risk,MindOptionPhysicalSettlement.deliveryReserve(legs));
        } catch(IllegalArgumentException|ArithmeticException invalid){return result(now,room,"BLOCKED","BASKET_RISK_INVALID",signal.strategy(),null,null,null);}
        // Do not trade an uneconomic debit/credit structure with the wrong cash-flow sign.
        boolean credit=List.of("strategy.STR-185","strategy.STR-186","strategy.STR-188","strategy.STR-194","strategy.STR-195","strategy.STR-196","strategy.STR-197","strategy.STR-202").contains(signal.strategy())||MindOptionIvRankExecution.HIGH.equals(signal.regime());
        // A 1x2 put or call ratio may open for a small debit or credit; its risk is the bounded expiry loss.
        boolean eitherSign=signal.strategy().startsWith("experimental.")&&!cross||List.of("strategy.STR-189","strategy.STR-190","strategy.STR-191").contains(signal.strategy());
        if(credit&&entry.net()<=0||!credit&&entry.net()>=0&&!eitherSign)
            return result(now,room,"NO_TRADE","BASKET_NET_PREMIUM_INVALID",signal.strategy(),null,null,null);
        if(risk>riskBudget(wallet,locked,margin!=null))return result(now,room,"NO_TRADE","BASKET_RISK_BUDGET_EXCEEDED",signal.strategy(),null,null,null);
        // No paper wallet: one lot per basket, skipped when its bounded maximum loss is above the room cap.
        // Unbounded (naked short) structures stay an experimental category measured against their stress reserve.
        Long boundedLoss=boundedMaxLoss(legs);
        if(boundedLoss!=null){
            boolean boughtOption=opportunity!=null&&!"SWING".equals(wallet.focus())
                &&MindOptionExitPolicy.SINGLE_LONG.contains(signal.strategy())&&legs.size()==1&&legs.getFirst().quantity()>0;
            // A bought call or put is limited by its premium stop; its true maximum loss is still recorded.
            var sized=boughtOption?in.aitradingsystem.mind.PaperSizingPolicy.boughtOption(sizingEngine(wallet.focus()),boundedLoss,
                    MindOptionExitPolicy.LONG_PREMIUM.stopBps(),Math.addExact(Math.multiplyExact(2,entry.fees()),Math.multiplyExact(2,halfSpread(legs.getFirst()))))
                :in.aitradingsystem.mind.PaperSizingPolicy.optionBasket(sizingEngine(wallet.focus()),boundedLoss);
            if(sized.skipReason()!=null)return result(now,room,"NO_TRADE","SIZING_"+sized.skipReason(),signal.strategy(),null,null,null);
        }
        if(opportunity!=null){
            // Crossing every spread and paying charges twice must leave the strategy room to work.
            long cost=Math.multiplyExact(2,entry.fees());
            for(var l:legs)cost=Math.addExact(cost,Math.multiplyExact(2,halfSpread(l)));
            if(!MindOptionExitPolicy.affordable(risk,cost))
                return result(now,room,"NO_TRADE","OPTIONS_TRADING_COST_TOO_HIGH",signal.strategy(),null,null,null);
        }
        long plannedLoss=boundedLoss!=null?boundedLoss:Math.max(1,risk);
        Instant entryAt=clock.instant();
        if(!calendar.isInsideFnoSession(entryAt)||!entryAt.atZone(IST).toLocalTime().isBefore(LocalTime.of(14,55)))
            return result(now,room,"NO_TRADE","BASKET_ENTRY_CUTOFF",signal.strategy(),null,null,null);
        UUID id=UUID.randomUUID();
        String symbol=FnoLongOptionCrossoverV1.UNDERLYING.equals(underlying)?"NIFTY":discovery.underlyingSymbol(underlying);
        if(symbol==null)return result(now,room,"BLOCKED","BASKET_UNDERLYING_SYMBOL_UNAVAILABLE",signal.strategy(),null,null,null);
        var evidence=trendlyneDecision(signal.strategy(),underlying,symbol,wallet.focus());
        if(evidence.block())return result(now,room,"NO_TRADE",evidence.reason(),signal.strategy(),null,null,null);
        if(!forwardFresh(opportunity))return result(now,room,"BLOCKED","MIND_OPPORTUNITY_EXPIRED",signal.strategy(),null,null,null);
        if(opportunity!=null&&jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM mind_engine_observation WHERE engine=:engine
                AND symbol=:symbol AND strategy=:strategy AND evaluated_at>:evaluated)
            """).param("engine",opportunity.engine()).param("symbol",opportunity.underlying()).param("strategy",opportunity.strategy())
            .param("evaluated",java.sql.Timestamp.from(opportunity.evaluated())).query(Boolean.class).single())
            return result(now,room,"NO_TRADE","MIND_OPPORTUNITY_SUPERSEDED",signal.strategy(),null,null,null);
        MindOptionOwnedEquity.Coverage coverage=null;
        if(overlay){
            coverage=ownedEquity.lockCoverage(owner,underlying,lot,clock.instant());
            if(coverage==null)return result(now,room,"NO_TRADE","OWNED_EQUITY_UNRESERVED_LOT_OR_QUOTE_UNAVAILABLE",signal.strategy(),null,null,null);
            if(!MindOptionOwnedEquity.shape(signal.strategy(),parts,coverage.mark()))
                return result(now,room,"NO_TRADE","OWNED_EQUITY_SPOT_CHANGED",signal.strategy(),null,null,null);
            if(margin!=null)risk=Math.max(risk,MindOptionOwnedEquity.shortCallStress(legs,coverage.mark(),lot));
            if(risk>riskBudget(wallet,locked,margin!=null))return result(now,room,"NO_TRADE","BASKET_RISK_BUDGET_EXCEEDED",signal.strategy(),null,null,null);
        }
        if(eventTrade){
            prospectiveEvent=MindOptionEventForward.select(underlying,false,expiry.get(),clock.instant(),ivContext,
                MindOptionEventGate.load(jdbc,clock.instant(),45),calendar);
            if(!MindOptionEventForward.same(opportunity.plan(),prospectiveEvent))
                return result(now,room,"NO_TRADE","VOL_CRUSH_EVENT_EVIDENCE_CHANGED",signal.strategy(),null,null,null);
        }
        entryAt=clock.instant();
        if(coverage!=null&&coverage.markedAt().isBefore(entryAt.minusSeconds(15)))
            return result(now,room,"NO_TRADE","OWNED_EQUITY_QUOTE_STALE",signal.strategy(),null,null,null);
        if(!coherent(quoted,entryAt)||!entrySignalFresh(signal,opportunity)||!calendar.isInsideFnoSession(entryAt)
            ||!entryAt.atZone(IST).toLocalTime().isBefore(LocalTime.of(14,55)))
            return result(now,room,"BLOCKED","BASKET_QUOTES_OR_SIGNAL_STALE",signal.strategy(),null,null,null);
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",signal.strategy(),null,null,null);
        int inserted=jdbc.sql("""
            INSERT INTO mind_option_paper_basket(id,room_id,user_id,strategy_id,signal_at,expiry,locked_paise,entry_flow_paise,entry_fees_paise,created_at,margin_required_paise,margin_observed_at,intelligence_version,selection_score,
              underlying_key,underlying_symbol,settlement_kind,entry_regime,trendlyne_effect,exit_profile,learning_priority_adjustment,planned_max_loss_paise)
            VALUES(:id,:room,:owner,:strategy,:signal,:expiry,:locked,:flow,:fees,:at,:margin,:marginAt,:intelligenceVersion,:selectionScore,:underlying,:symbol,:settlement,:regime,:trendlyne,:exitProfile,:learningBonus,:plannedLoss)
            ON CONFLICT (room_id,underlying_key,strategy_id,signal_at) DO NOTHING
            """).param("id",id).param("underlying",underlying).param("symbol",symbol).param("settlement",stock?"PHYSICAL":"CASH")
            .param("plannedLoss",plannedLoss)
            .param("exitProfile",opportunity==null?null:MindOptionExitPolicy.choose(signal.strategy(),signal.regime(),!"SWING".equals(wallet.focus())).snapshot(),java.sql.Types.VARCHAR)
            .param("learningBonus",opportunity==null?null:learningBonus,java.sql.Types.INTEGER)
            .param("regime",signal.regime(),java.sql.Types.VARCHAR).param("trendlyne",evidence.effect()).param("room",room).param("owner",owner).param("strategy",signal.strategy()).param("signal",java.sql.Timestamp.from(signal.bar()))
            .param("expiry",expiry.get()).param("locked",risk).param("flow",entry.flow()).param("fees",entry.fees()).param("at",java.sql.Timestamp.from(entryAt))
            .param("margin",margin==null?null:margin.requiredPaise(),java.sql.Types.BIGINT)
            .param("marginAt",margin==null?null:java.sql.Timestamp.from(margin.fetchedAt()),java.sql.Types.TIMESTAMP)
            .param("intelligenceVersion",(intelligenceEnabled||opportunity!=null)?"options-intelligence.v1":null,java.sql.Types.VARCHAR)
            .param("selectionScore",(intelligenceEnabled||opportunity!=null)?priorities.get(signal.key()):null,java.sql.Types.INTEGER).update();
        if(inserted==0)return result(now,room,"NO_TRADE","BASKET_SIGNAL_ALREADY_TRADED",signal.strategy(),null,null,null);
        if(coverage!=null)ownedEquity.reserve(id,owner,underlying,coverage,entryAt);
        if(eventTrade)MindOptionEventForward.record(jdbc,id,room,prospectiveEvent,ivContext);
        for(var q:quoted){var l=q.leg();jdbc.sql("""
            INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,entry_exchange_at,entry_observed_at,expiry,entry_half_spread_paise)
            VALUES(:id,:key,:type,:strike,:qty,:price,:exchange,:observed,:expiry,:halfSpread)
            """).param("id",id).param("halfSpread",halfSpread(l)).param("key",l.key()).param("type",l.type()).param("strike",l.strike()).param("qty",l.quantity())
            .param("price",l.quantity()>0?l.ask():l.bid()).param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed())).param("expiry",q.expiry()).update();}
        if("EXPIRY_ROLL".equals(signal.regime())){
            var from=jdbc.sql("""
                UPDATE mind_option_roll_intent SET consumed_basket=:id,consumed_at=:at
                WHERE room_id=:room AND user_id=:owner AND underlying_key=:underlying AND strategy_id=:strategy
                  AND created_at=:bar AND consumed_at IS NULL RETURNING from_basket
                """).param("id",id).param("at",java.sql.Timestamp.from(entryAt)).param("room",room).param("owner",owner)
                .param("underlying",underlying).param("strategy",signal.strategy()).param("bar",java.sql.Timestamp.from(signal.bar()))
                .query(UUID.class).optional();
            if(from.isEmpty())throw new IllegalStateException("BASKET_ROLL_INTENT_MISSING");
            jdbc.sql("UPDATE mind_option_paper_basket SET rolled_from=:from WHERE id=:id").param("from",from.get()).param("id",id).update();
        }
        long cash=wallet.cash()-risk;updateWallet(owner,room,cash,0);if(wallet.unlimited())cash=Math.max(0,cash);
        return result(now,room,"FILLED_PENDING_AUDIT","EXPIRY_ROLL".equals(signal.regime())?"BASKET_EXPIRY_ROLL_ENTRY":"BASKET_ATOMIC_ENTRY","ENTER",signal.strategy(),id,0L,cash);
    }
    /** Expiry maximum loss of the basket, or null when it is unbounded (net short calls). */
    static Long boundedMaxLoss(List<FnoBasketPayoff.Leg> legs){
        try{return FnoBasketPayoff.maxLoss(legs);}catch(IllegalArgumentException|ArithmeticException unbounded){return null;}
    }
    static String sizingEngine(String focus){return "SWING".equals(focus)?"OPTIONS_POSITIONAL":"OPTIONS_INTRADAY";}

    static long riskBudget(Wallet wallet,long locked){
        // Keep at least half initial capital outside estimated expiry-risk locks;
        // individual structures retain the existing 10% initial-capital cap.
        return riskBudget(wallet,locked,false);
    }
    static long riskBudget(Wallet wallet,long locked,boolean margin){
        if(wallet.debt()>0)return 0;
        if(wallet.unlimited())return Long.MAX_VALUE;
        return Math.max(0,Math.min(Math.min(wallet.initial()/(margin?2:10),wallet.cash()),wallet.initial()/2-locked));
    }
    static Signal nextCandidate(List<Signal> candidates,Set<String> unavailable,Instant now){
        if(candidates.isEmpty())return null;
        // Rotate through eligible structures on every 20-second slot, not once a day.
        // Already open or previously entered for this signal are skipped.
        int start=Math.floorMod(Math.floorDiv(now.getEpochSecond(),20),candidates.size());
        for(int offset=0;offset<candidates.size();offset++){
            var signal=candidates.get((start+offset)%candidates.size());
            if(!unavailable.contains(signal.key()))return signal;
        }
        return null;
    }
    /** A bounded, room-local forward-test adjustment. No optimization on
     * fewer than 20 realized baskets, and never override a hard data gate. */
    private Map<String,Integer> performancePriorities(UUID owner,UUID room,Instant now){
        record Outcome(String strategy,long pnl,long locked){}
        var recent=jdbc.sql("""
            SELECT strategy_id,realized_pnl_paise,locked_paise FROM mind_option_paper_basket
            WHERE room_id=:room AND user_id=:owner AND closed_at IS NOT NULL
                AND closed_at<=:now AND closed_at>=:since
            ORDER BY closed_at DESC,id LIMIT 540
            """).param("room",room).param("owner",owner).param("now",java.sql.Timestamp.from(now))
            .param("since",java.sql.Timestamp.from(now.minus(Duration.ofDays(90))))
            .query((rs,i)->new Outcome(rs.getString(1),rs.getLong(2),rs.getLong(3))).list();
        Map<String,List<Double>> outcomes=new HashMap<>();
        for(var row:recent){
            if(row.locked()<=0)continue;
            var returns=outcomes.computeIfAbsent(row.strategy(),k->new ArrayList<>());
            if(returns.size()<30)returns.add((double)row.pnl()/row.locked());
        }
        Map<String,Integer> scores=new HashMap<>();
        outcomes.forEach((strategy,returns)->scores.put(strategy,performanceAdjustment(returns)));
        return scores;
    }
    static int performanceAdjustment(List<Double> returns){
        if(returns.size()<20)return 0;
        var sorted=returns.stream().filter(Double::isFinite).sorted().toList();
        if(sorted.size()<20)return 0;
        double median=(sorted.get((sorted.size()-1)/2)+sorted.get(sorted.size()/2))/2;
        return (int)Math.round(Math.max(-10,Math.min(10,median*100)));
    }
    static Signal rankedCandidate(List<Signal> candidates,Set<String> unavailable,Map<String,Integer> scores,Instant now){
        var eligible=candidates.stream().filter(c->!unavailable.contains(c.key())&&scores.getOrDefault(c.key(),0)>0)
            .sorted(Comparator.<Signal>comparingInt(c->scores.get(c.key())).reversed().thenComparing(Comparator.comparing((Signal c)->c.key()))).toList();
        if(eligible.isEmpty())return null;
        // Give the highest-ranked eligible structure three slots, but retain
        // deterministic exploration rather than starving other PAPER strategies.
        int slot=Math.floorMod(Math.floorDiv(now.getEpochSecond(),20),eligible.size()+2);
        return eligible.get(Math.max(0,slot-2));
    }
    private List<Signal> signals(Instant now){
        var out=new ArrayList<Signal>(niftySignals(now));
        for(var underlying:parseUnderlyings(extraUnderlyings)){
            try{out.addAll(regimeSignals(underlying,research.basketRegime(underlying,clock.instant()),marginEnabled(),intelligenceEnabled));}
            catch(RuntimeException unavailable){/* one underlying's missing bars never blocks the others */}
        }
        return out;
    }
    /**
     * Regime baskets for a non-NIFTY underlying: same structures as NIFTY's regime path,
     * without cross-expiry spreads; stocks additionally exclude naked short premium.
     */
    static List<Signal> regimeSignals(String underlying,CustomerMindFnoResearchController.BasketRegime regime,boolean margin,boolean intelligence){
        if(regime==null||underlying==null||regime.bar()==null||regime.anchor()==null)return List.of();
        List<String> strategies=switch(regime.kind()){
            case "RANGE" -> intelligence?List.of("strategy.STR-196","strategy.STR-197","strategy.STR-198",
                "experimental.CALL_BROKEN_WING_BUTTERFLY","experimental.PUT_BROKEN_WING_BUTTERFLY"):List.of("strategy.STR-196","strategy.STR-197","strategy.STR-198");
            case "EXPANSION" -> List.of("strategy.STR-192","strategy.STR-193");
            case "TREND_UP" -> intelligence?List.of("strategy.STR-183","strategy.STR-185","strategy.STR-181","experimental.CALL_BACKSPREAD"):List.of();
            case "TREND_DOWN" -> intelligence?List.of("strategy.STR-184","strategy.STR-186","strategy.STR-182","experimental.PUT_BACKSPREAD"):List.of();
            default -> List.of();
        };
        var eligible=new ArrayList<>(strategies);
        if(margin&&"RANGE".equals(regime.kind())&&!stockUnderlying(underlying))eligible.addAll(List.of("strategy.STR-194","strategy.STR-195"));
        return eligible.stream().map(id->new Signal(id,regime.bar(),regime.anchor(),underlying,regime.kind())).toList();
    }
    private List<Signal> niftySignals(Instant now){
        var d=research.inspectForOwnedPaperWorker();
        if(d!=null&&"RESEARCH_CANDIDATE".equals(d.status())&&FnoIntradayOptionResearchV1.CONTRACT.equals(d.contractVersion())
                &&FnoIntradayOptionResearchV1.freshClose(d.latestCompletedCloseAt(),clock.instant())&&d.strike()!=null&&d.signal()!=null){
            List<String> strategies=switch(d.signal()){
                case "BUY_CALL_RESEARCH" -> List.of("strategy.STR-183","strategy.STR-185","experimental.CALL_BACKSPREAD","strategy.STR-181");
                case "BUY_PUT_RESEARCH" -> List.of("strategy.STR-184","strategy.STR-186","experimental.PUT_BACKSPREAD","strategy.STR-182");
                default -> List.of();
            };
            var eligible=new ArrayList<>(strategies);
            if(marginEnabled()&&!eligible.isEmpty())eligible.add("BUY_CALL_RESEARCH".equals(d.signal())?"strategy.STR-200":"experimental.PUT_DIAGONAL");
            String kind="BUY_CALL_RESEARCH".equals(d.signal())?"CROSSOVER_CALL":"CROSSOVER_PUT";
            return eligible.stream().map(id->new Signal(id,d.latestCompletedCloseAt(),d.strike(),FnoLongOptionCrossoverV1.UNDERLYING,kind)).toList();
        }
        if(d==null||!"NO_TRADE".equals(d.status())||!"NO_NEW_DIRECTIONAL_CROSSOVER".equals(d.reasonCode()))return List.of();
        var regime=research.basketRegime(clock.instant());
        if(regime==null)return List.of();
        List<String> strategies=switch(regime.kind()){
            case "RANGE" -> intelligenceEnabled?List.of("strategy.STR-196","strategy.STR-197","strategy.STR-198",
                "experimental.CALL_BROKEN_WING_BUTTERFLY","experimental.PUT_BROKEN_WING_BUTTERFLY"):List.of("strategy.STR-196","strategy.STR-197","strategy.STR-198");
            case "EXPANSION" -> List.of("strategy.STR-192","strategy.STR-193");
            case "TREND_UP" -> intelligenceEnabled?List.of("strategy.STR-183","strategy.STR-185","strategy.STR-181","experimental.CALL_BACKSPREAD","strategy.STR-191"):List.of();
            case "TREND_DOWN" -> intelligenceEnabled?List.of("strategy.STR-184","strategy.STR-186","strategy.STR-182","experimental.PUT_BACKSPREAD"):List.of();
            default -> List.of();
        };
        var eligible=new ArrayList<>(strategies);
        if(marginEnabled()&&"RANGE".equals(regime.kind()))eligible.addAll(List.of("strategy.STR-194","strategy.STR-195","strategy.STR-199"));
        return eligible.stream().map(id->new Signal(id,regime.bar(),regime.anchor(),FnoLongOptionCrossoverV1.UNDERLYING,regime.kind())).toList();
    }

    /** Only explicit, fresh, adverse closed-bar research invalidates an existing setup.
     * A missing chain, stale data or generic NO_TRADE is not an exit signal. */
    private boolean adverseResearch(Basket b,Instant now,boolean positional){
        return jdbc.sql("""
            SELECT o.reason,o.bar_at,o.evaluated_at,b.created_at,b.entry_regime
            FROM mind_option_paper_basket b JOIN mind_engine_observation o
              ON o.engine=:engine AND o.symbol=b.underlying_key AND o.strategy=b.strategy_id
            WHERE b.id=:id AND o.evaluated_at<=:now
            ORDER BY o.evaluated_at DESC,o.cycle_at DESC LIMIT 1
            """).param("id",b.id()).param("engine",positional?"OPTIONS_POSITIONAL":"OPTIONS_INTRADAY").param("now",java.sql.Timestamp.from(now))
            .query((rs,i)-> {
                Instant bar=rs.getTimestamp(2)==null?null:rs.getTimestamp(2).toInstant();
                Instant observed=rs.getTimestamp(3).toInstant(),entered=rs.getTimestamp(4).toInstant();
                return positional?MindOptionExitPolicy.adversePositional(b.strategy(),rs.getString(5),rs.getString(1),
                    bar,observed,entered,now,calendar):MindOptionExitPolicy.adverse(b.strategy(),rs.getString(5),rs.getString(1),bar,observed,entered,now);
            })
            .optional().orElse(false);
    }

    private void recordMonitoring(UUID id,CustomerMindFnoPaperCycleService.CycleResult outcome){
        // One immutable transition per change, plus a persisted heartbeat for every inspected basket.
        jdbc.sql("""
            INSERT INTO mind_option_position_event(basket_id,evaluated_at,status,reason)
            SELECT id,:at,:status,:reason FROM mind_option_paper_basket WHERE id=:id
              AND (monitor_status IS DISTINCT FROM :status OR monitor_reason IS DISTINCT FROM :reason)
            """).param("id",id).param("at",java.sql.Timestamp.from(clock.instant()))
            .param("status",outcome.status()).param("reason",outcome.reasonCode()).update();
        jdbc.sql("""
            UPDATE mind_option_paper_basket SET monitor_checked_at=:at,monitor_status=:status,monitor_reason=:reason WHERE id=:id
            """).param("id",id).param("at",java.sql.Timestamp.from(clock.instant()))
            .param("status",outcome.status()).param("reason",outcome.reasonCode()).update();
    }

    /** First moment each open basket's price exit was seen; lost on restart, which only restarts the wait. */
    private final Map<UUID,Instant> priceBreaches=new java.util.concurrent.ConcurrentHashMap<>();
    private CustomerMindFnoPaperCycleService.CycleResult closeIfNeeded(UUID owner,UUID room,Wallet wallet,Basket b,Instant now,Instant lease,boolean entriesPaused){
        var rows=jdbc.sql("SELECT instrument_key,option_type,strike,signed_quantity,expiry FROM mind_option_paper_basket_leg WHERE basket_id=:id AND exit_price IS NULL ORDER BY instrument_key")
            .param("id",b.id()).query((rs,i)->new Holding(rs.getString(1),rs.getString(2),rs.getBigDecimal(3),rs.getInt(4),rs.getObject(5,LocalDate.class))).list();
        if(rows.isEmpty())throw new IllegalStateException("BASKET_MISSING_LEGS");
        Map<LocalDate,SettlementMark> spots=new HashMap<>();
        Map<String,Long> shortfalls=new HashMap<>();
        List<Quoted> quotes=new ArrayList<>();
        List<Settled> settled=new ArrayList<>();
        long flow=0,fees=0;
        for(var h:rows){
            if(MindOptionSettlementController.expired(h.expiry(),now)){
                // Physical delivery of stock options is not simulated; never book it from a cash price.
                if(b.physical())return result(now,room,"BLOCKED","STOCK_OPTION_PHYSICAL_SETTLEMENT_UNSUPPORTED",b.strategy(),null,null,null);
                var spot=spots.get(h.expiry());
                if(spot==null){
                    var found=jdbc.sql("SELECT underlying_price,source_kind FROM mind_option_nifty_settlement WHERE underlying_key=:underlying AND expiry=:expiry AND recorded_at<=:now")
                        .param("underlying",b.underlying()).param("expiry",h.expiry()).param("now",java.sql.Timestamp.from(now)).query((rs,i)->new SettlementMark(rs.getBigDecimal(1),rs.getString(2))).optional();
                    if(found.isEmpty())return result(now,room,"BLOCKED","BASKET_EXPIRY_SETTLEMENT_REQUIRED",b.strategy(),null,null,null);
                    spot=found.get();spots.put(h.expiry(),spot);
                }
                var leg=new FnoBasketPayoff.SettlementLeg(h.type(),h.strike(),h.quantity());
                var value=FnoBasketPayoff.settle(List.of(leg),spot.price());
                flow=Math.addExact(flow,value.flow());fees=Math.addExact(fees,value.fees());
                settled.add(new Settled(h,FnoBasketPayoff.intrinsic(leg,spot.price())));
            }else{
                if(!calendar.isInsideFnoSession(now))return result(now,room,"HOLD","BASKET_SESSION_CLOSED",b.strategy(),null,null,null);
                var q=quote(h,false);
                if(q==null)return result(now,room,"HOLD","BASKET_EXIT_QUOTE_UNAVAILABLE",b.strategy(),null,null,null);
                var modelled=withDepth(q);
                shortfalls.put(h.key(),modelled.shortfall());
                quotes.add(modelled.quoted());
            }
        }
        if(!quotes.isEmpty()){
            if(!coherent(quotes,clock.instant()))return result(now,room,"HOLD","BASKET_EXIT_QUOTES_STALE",b.strategy(),null,null,null);
            var legs=quotes.stream().map(Quoted::leg).toList();FnoBasketPayoff.validate(legs);
            var value=FnoBasketPayoff.cash(legs,true);
            flow=Math.addExact(flow,value.flow());fees=Math.addExact(fees,value.fees());
        }
        long pnl=Math.addExact(b.entryNet(),Math.subtractExact(flow,fees));
        var local=clock.instant().atZone(IST);
        boolean cutoff=(!"SWING".equals(wallet.focus())&&b.createdAt()!=null&&b.createdAt().atZone(IST).toLocalDate().isBefore(local.toLocalDate()))
            ||(!"SWING".equals(wallet.focus())||!b.expiry().isAfter(local.toLocalDate()))&&!local.toLocalTime().isBefore(LocalTime.of(15,15))
            // Stock options: close by 15:15 the day before expiry, or at once on expiry day, before physical settlement.
            ||b.physical()&&MindOptionForwardPlan.physicalCutoff(b.expiry(),local,calendar);
        boolean liquidate=b.currentMargin()!=null&&Math.addExact(b.locked(),pnl)<b.currentMargin()||wallet.debt()>0;
        var profile=MindOptionExitPolicy.restore(b.exitProfile());
        boolean drift=false,trail=false;
        boolean roll=!entriesPaused&&!wallet.halted()&&rollingEnabled&&settled.isEmpty()&&!quotes.isEmpty()
            &&(b.exitProfile()==null&&!forwardRoom(owner,room)||b.exitProfile()!=null&&forwardRoom(owner,room))
            &&!MindOptionEventForward.ID.equals(b.strategy())&&!MindOptionStrategyResearch.CONTEXT.contains(b.strategy())
            &&MindOptionRolling.shouldRoll(wallet.focus(),b.strategy(),b.physical(),b.rolled(),b.expiry(),local);
        if(intelligenceEnabled&&settled.isEmpty()&&!quotes.isEmpty()){
            long peak=Math.max(b.highWater()==null?0:b.highWater(),pnl);
            trail=profile.trailing(b.locked(),peak,pnl);
            if(b.highWater()==null||peak>b.highWater()){
                if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
                if(jdbc.sql("UPDATE mind_option_paper_basket SET high_water_pnl_paise=:peak WHERE id=:id AND closed_at IS NULL")
                    .param("peak",peak).param("id",b.id()).update()!=1)throw new IllegalStateException("BASKET_TRAILING_UPDATE_FAILED");
            }
            // De-risk an observed neutral basket instead of opening an
            // uncertified hedge/futures leg. Missing Greeks never block exits.
            if(MindOptionIntelligence.neutral(b.strategy()))drift=deltaDrift(quotes);
        }
        boolean positional="SWING".equals(wallet.focus());
        boolean regimeExit=settled.isEmpty()&&!quotes.isEmpty()&&(!positional||b.exitProfile()!=null)
            &&adverseResearch(b,clock.instant(),positional);
        long tradingCost=0;
        if(settled.isEmpty()&&!quotes.isEmpty()){
            tradingCost=jdbc.sql("""
                SELECT b.entry_fees_paise+COALESCE(b.adjustment_fees_paise,0)
                  +COALESCE((SELECT SUM(COALESCE(l.entry_half_spread_paise,0)+COALESCE(l.exit_half_spread_paise,0))
                      FROM mind_option_paper_basket_leg l WHERE l.basket_id=b.id),0)::bigint
                FROM mind_option_paper_basket b WHERE b.id=:id
                """).param("id",b.id()).query(Long.class).single();
            tradingCost=Math.addExact(tradingCost,fees);
            for(var q:quotes)tradingCost=Math.addExact(tradingCost,halfSpread(q.leg()));
        }
        String riskExit=MindOptionExitPolicy.priceReason(profile,b.locked(),pnl,tradingCost);
        if((riskExit!=null||trail)&&settled.isEmpty()&&!quotes.isEmpty()){
            var at=clock.instant();
            var since=priceBreaches.computeIfAbsent(b.id(),ignored->at);
            if(!MindOptionExitPolicy.priceExitConfirmed(since,at)){
                riskExit=null;trail=false;
            }
        }else priceBreaches.remove(b.id());
        if(riskExit==null&&positional&&b.exitProfile()!=null&&settled.isEmpty()&&!quotes.isEmpty()
            &&(MindOptionEventGate.SHORT_PREMIUM.contains(b.strategy())||MindOptionIvRankExecution.ID.equals(b.strategy())&&profile.equals(MindOptionExitPolicy.RANGE))
            &&MindOptionEventGate.blocking(MindOptionIvRankExecution.ID.equals(b.strategy())?"strategy.STR-196":b.strategy(),b.underlying(),local.toLocalDate(),b.expiry(),
                MindOptionEventGate.load(jdbc,clock.instant(),45))!=null)
            riskExit="OPTIONS_POSITIONAL_EVENT_RISK_EXIT";
        if(riskExit==null&&MindOptionEventForward.ID.equals(b.strategy())&&MindOptionEventForward.exitDue(jdbc,b.id(),clock.instant()))
            riskExit="OPTIONS_EVENT_POST_WINDOW_EXIT";
        // A defensive exit is final; do not turn a stop or adverse regime into an automatic re-entry.
        roll=roll&&!regimeExit&&!cutoff&&!liquidate&&!trail&&!drift&&riskExit==null;
        boolean basicExit=regimeExit||!settled.isEmpty()||cutoff||liquidate||trail||drift||roll||riskExit!=null;
        // Refresh mark-to-market margin periodically when the basket is still live.
        // Never delay an already-required defensive exit to fetch a margin estimate.
        if(!basicExit&&b.marginRequired()!=null&&(b.marginChecked()==null||b.marginChecked().isBefore(clock.instant().minusSeconds(120)))){
            if(!marginEnabled())return result(now,room,"HOLD","BASKET_MAINTENANCE_MARGIN_UNAVAILABLE",b.strategy(),null,null,null);
            var refreshed=margins.estimate(owner,wallet.focus(),quotes.stream().map(Quoted::leg).toList());
            if(refreshed.isEmpty())return result(now,room,"HOLD","BASKET_MAINTENANCE_MARGIN_UNAVAILABLE",b.strategy(),null,null,null);
            if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
            if(jdbc.sql("""
                UPDATE mind_option_paper_basket SET margin_current_required_paise=:margin,margin_checked_at=:at
                WHERE id=:id AND closed_at IS NULL
                """).param("margin",refreshed.get().requiredPaise()).param("at",java.sql.Timestamp.from(refreshed.get().fetchedAt()))
                .param("id",b.id()).update()!=1)throw new IllegalStateException("BASKET_MARGIN_UPDATE_FAILED");
            if(!coherent(quotes,clock.instant()))return result(now,room,"HOLD","BASKET_EXIT_QUOTES_STALE",b.strategy(),null,null,null);
            liquidate=Math.addExact(b.locked(),pnl)<refreshed.get().requiredPaise();
        }
        if(settled.isEmpty()&&!cutoff&&!liquidate&&!trail&&!drift&&!roll&&!regimeExit&&riskExit==null){
            if(!entriesPaused&&!wallet.halted()&&adjustmentsEnabled&&intelligenceEnabled&&!quotes.isEmpty()
                &&!MindOptionStrategyResearch.CONTEXT.contains(b.strategy())&&!MindOptionEventForward.ID.equals(b.strategy())){
                var adjusted=adjust(owner,room,wallet,b,clock.instant(),lease);
                if(adjusted!=null)return adjusted;
            }
            return result(now,room,"HOLD","BASKET_TARGET_STOP_NOT_REACHED",b.strategy(),null,null,null);
        }
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
        if(!quotes.isEmpty()&&!coherent(quotes,clock.instant()))
            return result(now,room,"HOLD","BASKET_EXIT_QUOTES_STALE",b.strategy(),null,null,null);
        for(var q:quotes){var l=q.leg();
            if(jdbc.sql("""
                UPDATE mind_option_paper_basket_leg SET exit_price=:price,exit_exchange_at=:exchange,exit_observed_at=:observed,exit_half_spread_paise=:halfSpread,
                  exit_depth_shortfall=:shortfall
                WHERE basket_id=:id AND instrument_key=:key AND exit_price IS NULL
                """).param("id",b.id()).param("halfSpread",halfSpread(l)).param("shortfall",Math.toIntExact(Math.min(Integer.MAX_VALUE,shortfalls.getOrDefault(l.key(),0L))))
                .param("key",l.key()).param("price",l.quantity()>0?l.bid():l.ask())
                .param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed())).update()!=1)
                throw new IllegalStateException("BASKET_CLOSE_LEG_MISMATCH");
        }
        for(var h:settled){
            if(jdbc.sql("""
                UPDATE mind_option_paper_basket_leg SET exit_price=:price,settlement_expiry=:expiry
                WHERE basket_id=:id AND instrument_key=:key AND exit_price IS NULL
                """).param("id",b.id()).param("key",h.holding().key()).param("price",h.price()).param("expiry",h.holding().expiry()).update()!=1)
                throw new IllegalStateException("BASKET_SETTLEMENT_LEG_MISMATCH");
        }
        if(jdbc.sql("""
            UPDATE mind_option_paper_basket SET closed_at=:at,settlement_expiry=:expiry,
              exit_flow_paise=:flow,exit_fees_paise=:fees,realized_pnl_paise=:pnl
            WHERE id=:id AND closed_at IS NULL
            """).param("id",b.id()).param("expiry",settled.isEmpty()?null:b.expiry(),java.sql.Types.DATE).param("at",java.sql.Timestamp.from(now))
            .param("flow",flow).param("fees",fees).param("pnl",pnl).update()!=1)
            throw new IllegalStateException("BASKET_CLOSE_UPDATE_FAILED");
        if(MindOptionStrategyResearch.CONTEXT.contains(b.strategy())){
            if(ownedEquity==null)throw new IllegalStateException("OWNED_EQUITY_CUSTODY_UNAVAILABLE");
            ownedEquity.release(b.id(),owner,clock.instant(),pnl);
        }
        long net=Math.addExact(Math.subtractExact(wallet.cash(),wallet.debt()),Math.addExact(b.locked(),pnl));
        updateWallet(owner,room,net,pnl);
        if(wallet.unlimited())net=Math.max(0,net);
        if(roll&&net>=0){
            jdbc.sql("""
                INSERT INTO mind_option_roll_intent(id,room_id,user_id,from_basket,underlying_key,strategy_id,created_at,expires_at)
                VALUES(:id,:room,:owner,:from,:underlying,:strategy,:at,:expires) ON CONFLICT (from_basket) DO NOTHING
                """).param("id",UUID.randomUUID()).param("room",room).param("owner",owner).param("from",b.id())
                .param("underlying",b.underlying()).param("strategy",b.strategy()).param("at",java.sql.Timestamp.from(now))
                .param("expires",java.sql.Timestamp.from(MindOptionRolling.intentExpiry(local))).update();
            return result(now,room,"FILLED_PENDING_AUDIT","BASKET_EXPIRY_ROLL_EXIT","EXIT",b.strategy(),b.id(),pnl,Math.max(0,net));
        }
        String reason=net<0?"BASKET_EXIT_VIRTUAL_DEBT":liquidate?"BASKET_MARGIN_LIQUIDATION":
            settled.isEmpty()?(drift?"OPTIONS_DELTA_DRIFT_EXIT":trail?"OPTIONS_TRAILING_EXIT":cutoff?"OPTIONS_INTRADAY_OR_EXPIRY_CUTOFF":regimeExit?"OPTIONS_REGIME_INVALIDATED":riskExit!=null?riskExit:"BASKET_ATOMIC_EXIT"):quotes.isEmpty()?(spots.values().stream().allMatch(m->"NSE_ARCHIVE_HTTPS".equals(m.sourceKind()))?"BASKET_ARCHIVE_EXPIRY_SETTLEMENT":"BASKET_ATTESTED_EXPIRY_SETTLEMENT"):"BASKET_MIXED_EXPIRY_CLOSE";
        return result(now,room,"FILLED_PENDING_AUDIT",reason,"EXIT",b.strategy(),b.id(),pnl,Math.max(0,net));
    }
    /**
     * One PAPER adjustment for an open basket that is not exiting. Every trade is
     * filled at the executable side of the same fresh observation the decision
     * used; anything missing, changed or unaffordable leaves the basket unchanged.
     */
    private CustomerMindFnoPaperCycleService.CycleResult adjust(UUID owner,UUID room,Wallet wallet,Basket b,Instant now,Instant lease){
        if(!MindOptionPositionManager.shortPremium(b.strategy())&&!MindOptionPositionManager.longPremium(b.strategy())
            &&!MindOptionPositionManager.fourLeg(b.strategy()))return null;
        if(!calendar.isInsideFnoSession(now)||!now.atZone(IST).toLocalTime().isBefore(LocalTime.of(15,0)))return null;
        if(wallet.debt()>0||wallet.halted())return null;
        record Row(MindOptionPositionManager.Held held,LocalDate expiry,boolean open){}
        var rows=jdbc.sql("SELECT instrument_key,option_type,strike,signed_quantity,entry_price,expiry,exit_price IS NULL FROM mind_option_paper_basket_leg WHERE basket_id=:id ORDER BY instrument_key")
            .param("id",b.id()).query((rs,i)->new Row(new MindOptionPositionManager.Held(rs.getString(1),rs.getString(2),rs.getBigDecimal(3),rs.getInt(4),rs.getBigDecimal(5)),
                rs.getObject(6,LocalDate.class),rs.getBoolean(7))).list();
        var held=rows.stream().filter(Row::open).map(Row::held).toList();
        if(held.isEmpty()||rows.stream().filter(Row::open).anyMatch(r->!b.expiry().equals(r.expiry())))return null;
        var everHeld=new HashSet<String>();rows.forEach(r->everHeld.add(r.held().key()));
        int count=jdbc.sql("SELECT adjustment_count FROM mind_option_paper_basket WHERE id=:id AND closed_at IS NULL")
            .param("id",b.id()).query(Integer.class).optional().orElse(MindOptionPositionManager.MAX_ADJUSTMENTS);
        var market=paperMarketFor(b.underlying(),b.expiry());
        if(market==null||!b.underlying().equals(market.underlyingKey())||!b.expiry().equals(market.expiry())
                ||!market.displayRightsVerified()||!"FRESH_QUOTES".equals(market.status()))return null;
        var decision=MindOptionPositionManager.decide(b.strategy(),held,market.strikes(),count,everHeld,clock.instant());
        if(!decision.actionable())return null;
        // Re-quote every traded contract and require the decision's exact observation.
        Map<String,Quoted> traded=new LinkedHashMap<>();
        for(var t:decision.trades()){
            var q=quote(new Holding(t.key(),t.type(),t.strike(),t.quantity(),b.expiry()),!t.closesHeld());
            var o=t.observation();
            if(q==null||!Objects.equals(q.exchange(),o.exchangeAt())||!Objects.equals(q.observed(),o.observedAt())
                    ||q.leg().bid().compareTo(o.bid())!=0||q.leg().ask().compareTo(o.ask())!=0)return null;
            traded.put(t.key(),q);
        }
        // Resulting open basket at current executable quotes.
        List<FnoBasketPayoff.Leg> after=new ArrayList<>();
        for(var h:held){
            if(traded.containsKey(h.key()))continue;
            var q=quote(new Holding(h.key(),h.type(),h.strike(),h.quantity(),b.expiry()),false);
            if(q==null)return null;
            after.add(q.leg());
        }
        for(var t:decision.trades())if(!t.closesHeld())after.add(traded.get(t.key()).leg());
        var all=new ArrayList<Quoted>(traded.values());
        if(!coherent(all,clock.instant()))return null;
        long flow=0;List<MindOptionChargeSchedule.Trade> orders=new ArrayList<>();
        for(var t:decision.trades()){
            long n=FnoBasketPayoff.paise(t.price().multiply(BigDecimal.valueOf(Math.abs(t.quantity()))));
            if(n<=0)return null;
            flow=Math.addExact(flow,t.quantity()>0?-n:n);
            orders.add(new MindOptionChargeSchedule.Trade(n,t.quantity()>0));
        }
        var charges=new MindOptionChargeSchedule(brokeragePerOrderPaise).charges(orders);
        long realised=Math.addExact(b.entryNet(),Math.subtractExact(flow,charges.total()));
        long required;Long marginRequired=null;Instant marginAt=null;
        try{
            FnoBasketPayoff.validate(after);
            if(marginStrategy(b.strategy())){
                if(!marginEnabled())return null;
                var estimate=margins.estimate(owner,wallet.focus(),after);
                if(estimate.isEmpty())return null;
                marginRequired=estimate.get().requiredPaise();marginAt=estimate.get().fetchedAt();
                required=estimate.get().reservePaise();
                if(!coherent(all,clock.instant()))return null;
            }else required=FnoBasketPayoff.requiredLock(after,realised);
        }catch(IllegalArgumentException|ArithmeticException invalid){return null;}
        long newLocked=Math.max(b.locked(),required);
        long extra=newLocked-b.locked();
        // Not affordable: keep the basket as it is; the normal stop/target/drift exits still apply.
        if(!wallet.unlimited()&&extra>wallet.cash())return null;
        if(!leaseValid(owner,room,lease))return result(now,room,"BLOCKED","BASKET_LEASE_EXPIRED",b.strategy(),null,null,null);
        UUID id=UUID.randomUUID();
        Instant at=clock.instant();
        jdbc.sql("""
            INSERT INTO mind_option_paper_basket_adjustment(id,basket_id,kind,reason,decided_at,net_delta_before,net_delta_after,
              flow_paise,fees_paise,brokerage_paise,stt_paise,exchange_paise,sebi_paise,stamp_paise,gst_paise,charge_schedule,
              locked_before_paise,locked_after_paise)
            VALUES(:id,:basket,:kind,:reason,:at,:before,:after,:flow,:fees,:brokerage,:stt,:exchange,:sebi,:stamp,:gst,:schedule,:lockedBefore,:lockedAfter)
            """).param("id",id).param("basket",b.id()).param("kind",decision.kind()).param("reason",decision.reason())
            .param("at",java.sql.Timestamp.from(at)).param("before",decision.deltaBefore()).param("after",decision.deltaAfter())
            .param("flow",flow).param("fees",charges.total()).param("brokerage",charges.brokerage()).param("stt",charges.stt())
            .param("exchange",charges.exchange()).param("sebi",charges.sebi()).param("stamp",charges.stamp()).param("gst",charges.gst())
            .param("schedule",MindOptionChargeSchedule.ID).param("lockedBefore",b.locked()).param("lockedAfter",newLocked).update();
        for(var t:decision.trades()){
            var q=traded.get(t.key());
            if(t.closesHeld()){
                if(jdbc.sql("""
                    UPDATE mind_option_paper_basket_leg SET exit_price=:price,exit_exchange_at=:exchange,exit_observed_at=:observed,closed_by_adjustment=:adj,
                      exit_half_spread_paise=:halfSpread
                    WHERE basket_id=:id AND instrument_key=:key AND exit_price IS NULL AND signed_quantity=:qty
                    """).param("id",b.id()).param("halfSpread",halfSpread(q.leg())).param("key",t.key()).param("price",t.price()).param("qty",-t.quantity())
                    .param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed()))
                    .param("adj",id).update()!=1)throw new IllegalStateException("BASKET_ADJUSTMENT_LEG_MISMATCH");
            }else jdbc.sql("""
                INSERT INTO mind_option_paper_basket_leg(basket_id,instrument_key,option_type,strike,signed_quantity,entry_price,entry_exchange_at,entry_observed_at,expiry,opened_by_adjustment,entry_half_spread_paise)
                VALUES(:id,:key,:type,:strike,:qty,:price,:exchange,:observed,:expiry,:adj,:halfSpread)
                """).param("id",b.id()).param("halfSpread",halfSpread(q.leg())).param("key",t.key()).param("type",t.type()).param("strike",t.strike()).param("qty",t.quantity())
                .param("price",t.price()).param("exchange",java.sql.Timestamp.from(q.exchange())).param("observed",java.sql.Timestamp.from(q.observed()))
                .param("expiry",b.expiry()).param("adj",id).update();
        }
        if(jdbc.sql("""
            UPDATE mind_option_paper_basket SET adjustment_flow_paise=adjustment_flow_paise+:flow,adjustment_fees_paise=adjustment_fees_paise+:fees,
              adjustment_count=adjustment_count+1,locked_paise=:locked,
              margin_current_required_paise=COALESCE(:margin,margin_current_required_paise),margin_checked_at=COALESCE(:marginAt,margin_checked_at)
            WHERE id=:id AND closed_at IS NULL AND adjustment_count=:count
            """).param("flow",flow).param("fees",charges.total()).param("locked",newLocked).param("id",b.id()).param("count",count)
            .param("margin",marginRequired,java.sql.Types.BIGINT).param("marginAt",marginAt==null?null:java.sql.Timestamp.from(marginAt),java.sql.Types.TIMESTAMP)
            .update()!=1)throw new IllegalStateException("BASKET_ADJUSTMENT_UPDATE_FAILED");
        long cash=wallet.cash()-extra;
        if(extra>0)updateWallet(owner,room,cash,0);if(wallet.unlimited())cash=Math.max(0,cash);
        return result(now,room,"FILLED_PENDING_AUDIT","OPTIONS_"+decision.kind(),"ADJUST",b.strategy(),b.id(),0L,cash);
    }
    private boolean entrySignalFresh(Signal signal,ForwardOpportunity opportunity){
        return opportunity==null?signalFresh(signal):forwardFresh(opportunity);
    }
    private boolean signalFresh(Signal signal){
        if("EXPIRY_ROLL".equals(signal.regime()))
            return signal.bar()!=null&&!signal.bar().isAfter(clock.instant())&&signal.bar().isAfter(clock.instant().minus(Duration.ofMinutes(20)));
        return FnoIntradayOptionResearchV1.freshClose(signal.bar(),clock.instant());
    }
    private record Modelled(Quoted quoted,long shortfall){}
    /** Applies the conservative depth model to a quote close, using the same observation's displayed size. */
    private Modelled withDepth(Quoted q){
        var l=q.leg();
        boolean buy=l.quantity()<0; // closing a short buys at the ask
        Long displayed=null;
        var observed=feed.eligibleDisplayQuote(l.key());
        if(observed.isPresent()&&Objects.equals(observed.get().exchangeAt(),q.exchange()))
            displayed=buy?observed.get().askQuantity():observed.get().bidQuantity();
        var fill=MindOptionFillModel.fill(buy?l.ask():l.bid(),displayed,Math.abs((long)l.quantity()),buy,MindOptionFillModel.DEFAULT_TICK);
        if(fill.shortfall()==0)return new Modelled(q,0);
        var leg=buy?new FnoBasketPayoff.Leg(l.key(),l.type(),l.strike(),l.quantity(),l.bid().min(fill.price()),fill.price())
            :new FnoBasketPayoff.Leg(l.key(),l.type(),l.strike(),l.quantity(),fill.price(),l.ask().max(fill.price()));
        return new Modelled(new Quoted(leg,q.exchange(),q.observed(),q.expiry()),fill.shortfall());
    }

    public record OpenLeg(String instrumentKey,String type,BigDecimal strike,int quantity,LocalDate expiry,BigDecimal entryPrice,
                          BigDecimal bid,BigDecimal ask,boolean openedByAdjustment) {}
    public record OpenBasket(UUID id,String strategyId,String underlyingKey,LocalDate expiry,long lockedPaise,long realisedNetPaise,
                             int adjustments,String entryRegime,Instant createdAt,List<OpenLeg> legs,
                             Long unrealizedPaise,String markStatus,boolean liveMoney,Instant monitorCheckedAt,String monitorStatus,String monitorReason,String exitProfile,MindOptionOwnedEquity.Overlay equityOverlay) {
        public OpenBasket(UUID id,String strategyId,String underlyingKey,LocalDate expiry,long lockedPaise,long realisedNetPaise,
            int adjustments,String entryRegime,Instant createdAt,List<OpenLeg> legs,Long unrealizedPaise,String markStatus,boolean liveMoney,
            Instant monitorCheckedAt,String monitorStatus,String monitorReason,String exitProfile){
            this(id,strategyId,underlyingKey,expiry,lockedPaise,realisedNetPaise,adjustments,entryRegime,createdAt,legs,unrealizedPaise,markStatus,liveMoney,monitorCheckedAt,monitorStatus,monitorReason,exitProfile,null);
        }
        public OpenBasket(UUID id,String strategyId,String underlyingKey,LocalDate expiry,long lockedPaise,long realisedNetPaise,
            int adjustments,String entryRegime,Instant createdAt,List<OpenLeg> legs,Long unrealizedPaise,String markStatus,boolean liveMoney,
            Instant monitorCheckedAt,String monitorStatus,String monitorReason){
            this(id,strategyId,underlyingKey,expiry,lockedPaise,realisedNetPaise,adjustments,entryRegime,createdAt,legs,unrealizedPaise,markStatus,liveMoney,monitorCheckedAt,monitorStatus,monitorReason,null);
        }
    }
    private record OpenRow(UUID id,String strategy,String underlying,LocalDate expiry,long locked,long realised,int adjustments,String regime,Instant created,Instant monitorCheckedAt,String monitorStatus,String monitorReason,String exitProfile){}
    /** Read-only marks of every open basket; never mutates and never authorizes an order. */
    public List<OpenBasket> openBaskets(UUID owner,UUID room){
        var baskets=jdbc.sql("""
            SELECT id,strategy_id,underlying_key,expiry,locked_paise,entry_flow_paise-entry_fees_paise+adjustment_flow_paise-adjustment_fees_paise,
              adjustment_count,entry_regime,created_at,monitor_checked_at,monitor_status,monitor_reason,exit_profile
            FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner AND closed_at IS NULL ORDER BY created_at,id LIMIT 20
            """).param("room",room).param("owner",owner).query((rs,i)->new OpenRow(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getObject(4,LocalDate.class),rs.getLong(5),rs.getLong(6),rs.getInt(7),rs.getString(8),rs.getTimestamp(9).toInstant(),rs.getTimestamp(10)==null?null:rs.getTimestamp(10).toInstant(),rs.getString(11),rs.getString(12),rs.getString(13))).list();
        var out=new ArrayList<OpenBasket>();
        for(var b:baskets){
            var legs=jdbc.sql("""
                SELECT instrument_key,option_type,strike,signed_quantity,expiry,entry_price,opened_by_adjustment IS NOT NULL
                FROM mind_option_paper_basket_leg WHERE basket_id=:id AND exit_price IS NULL ORDER BY instrument_key
                """).param("id",b.id()).query((rs,i)->new OpenLeg(rs.getString(1),rs.getString(2),rs.getBigDecimal(3),rs.getInt(4),
                    rs.getObject(5,LocalDate.class),rs.getBigDecimal(6),null,null,rs.getBoolean(7))).list();
            var priced=new ArrayList<OpenLeg>();
            for(var l:legs){
                BigDecimal bid=null,ask=null;
                if(l.instrumentKey()!=null&&l.instrumentKey().matches("(NSE|BSE)_FO\\|[A-Za-z0-9._-]{1,64}")){
                    var q=feed.eligiblePaperQuote(l.instrumentKey());
                    if(q.isPresent()&&l.instrumentKey().equals(q.get().instrumentKey())){bid=q.get().bid();ask=q.get().ask();}
                }
                priced.add(new OpenLeg(l.instrumentKey(),l.type(),l.strike(),l.quantity(),l.expiry(),l.entryPrice(),bid,ask,l.openedByAdjustment()));
            }
            var mark=MindOptionOpenMarks.mark(b.realised(),priced.stream().map(l->new MindOptionOpenMarks.LegMark(l.instrumentKey(),l.type(),
                l.strike(),l.quantity(),l.entryPrice(),l.bid(),l.ask())).toList());
            out.add(new OpenBasket(b.id(),b.strategy(),b.underlying(),b.expiry(),b.locked(),b.realised(),b.adjustments(),b.regime(),b.created(),
                List.copyOf(priced),mark.unrealizedPaise(),mark.status(),false,b.monitorCheckedAt(),b.monitorStatus(),b.monitorReason(),b.exitProfile(),
                ownedEquity==null||!MindOptionStrategyResearch.CONTEXT.contains(b.strategy())?null:ownedEquity.overlay(b.id(),owner,clock.instant(),mark.unrealizedPaise())));
        }
        return List.copyOf(out);
    }

    /** Cost of crossing to the executable side versus the observed mid, for this leg's whole quantity. */
    static long halfSpread(FnoBasketPayoff.Leg l){
        if(l==null||l.bid()==null||l.ask()==null||l.ask().compareTo(l.bid())<0)return 0;
        return FnoBasketPayoff.paise(l.ask().subtract(l.bid()).divide(BigDecimal.valueOf(2)).multiply(BigDecimal.valueOf(Math.abs((long)l.quantity()))));
    }
    static boolean trailingExit(long locked,long peak,long pnl){
        if(locked<=0||peak<=0||pnl>peak)return false;
        var basis=BigDecimal.valueOf(locked);
        var best=BigDecimal.valueOf(peak);
        return best.compareTo(basis.multiply(new BigDecimal("0.10")))>=0
            &&best.subtract(BigDecimal.valueOf(pnl)).compareTo(basis.multiply(new BigDecimal("0.05")))>=0;
    }
    /** Net share-equivalent delta of every open leg in the room from currently observed Greeks; null if any is missing. */
    private BigDecimal roomDelta(List<Basket> open){
        BigDecimal total=BigDecimal.ZERO;
        for(var b:open){
            var legs=jdbc.sql("SELECT instrument_key,option_type,signed_quantity FROM mind_option_paper_basket_leg WHERE basket_id=:id AND exit_price IS NULL")
                .param("id",b.id()).query((rs,i)->new Object[]{rs.getString(1),rs.getString(2),rs.getInt(3)}).list();
            for(var l:legs){
                var observed=feed.eligibleDisplayQuote((String)l[0]);
                if(observed.isEmpty())return null;
                var d=observed.get().delta();
                if(d==null||d.abs().compareTo(BigDecimal.ONE)>0||("CE".equals(l[1])&&d.signum()<0)||("PE".equals(l[1])&&d.signum()>0))return null;
                total=total.add(d.multiply(BigDecimal.valueOf((Integer)l[2])));
            }
        }
        return total;
    }
    private boolean deltaDrift(List<Quoted> quotes){
        BigDecimal delta=BigDecimal.ZERO;long largest=0;
        for(var q:quotes){
            var l=q.leg();var observed=feed.eligibleDisplayQuote(l.key());
            if(observed.isEmpty())return false;
            var d=observed.get();
            if(d.delta()==null||d.delta().abs().compareTo(BigDecimal.ONE)>0
                ||("CE".equals(l.type())&&d.delta().signum()<0)||("PE".equals(l.type())&&d.delta().signum()>0)
                ||!Objects.equals(d.exchangeAt(),q.exchange())||!Objects.equals(d.observedAt(),q.observed()))return false;
            delta=delta.add(d.delta().multiply(BigDecimal.valueOf(l.quantity())));
            largest=Math.max(largest,Math.abs((long)l.quantity()));
        }
        return largest>0&&delta.abs().compareTo(BigDecimal.valueOf(largest).multiply(new BigDecimal("0.65")))>0;
    }
    private Quoted quote(Holding h,boolean entering){
        if(h.key()==null||!h.key().matches("(NSE|BSE)_FO\\|[A-Za-z0-9._-]{1,64}"))return null;
        var got=feed.eligiblePaperQuote(h.key());if(got.isEmpty())return null;var q=got.get();
        if(!h.key().equals(q.instrumentKey())||q.bid()==null||q.ask()==null||q.bid().signum()<=0||q.ask().compareTo(q.bid())<0
            ||entering&&!FnoPaperOptionEntrySpread.acceptable(q.bid(),q.ask()))return null;
        return new Quoted(new FnoBasketPayoff.Leg(h.key(),h.type(),h.strike(),h.quantity(),q.bid(),q.ask()),q.exchangeAt(),q.observedAt(),h.expiry());
    }
    private boolean coherent(List<Quoted> quotes,Instant now){
        if(quotes.isEmpty())return false;Instant earliest=now, latest=Instant.MIN;
        for(var q:quotes){if(q.exchange()==null||q.observed()==null||q.exchange().isAfter(q.observed())||q.observed().isAfter(now)
                ||Duration.between(q.exchange(),now).compareTo(Duration.ofSeconds(15))>0||!calendar.isInsideFnoSession(q.exchange()))return false;
            earliest=earliest.isBefore(q.exchange())?earliest:q.exchange();latest=latest.isAfter(q.exchange())?latest:q.exchange();}
        return Duration.between(earliest,latest).compareTo(Duration.ofSeconds(5))<=0;
    }
    private boolean leaseValid(UUID owner,UUID room,Instant lease){return jdbc.sql("""
        SELECT EXISTS(SELECT 1 FROM mind_fno_paper_automation WHERE room_id=:room AND user_id=:owner AND enabled=TRUE AND lease_until=:lease AND lease_until>clock_timestamp())
        """).param("room",room).param("owner",owner).param("lease",java.sql.Timestamp.from(lease)).query(Boolean.class).single();}
    private void updateWallet(UUID owner,UUID room,long cash,long pnl){
        if(cash<0 && MindSimulationCredit.cover(jdbc,owner,room,cash))cash=0;
        if(jdbc.sql("""
        UPDATE customer_paper_account SET available_cash_paise=:cash,option_debt_paise=:debt,halted=halted OR :debt>0,
          realized_pnl_paise=realized_pnl_paise+:pnl,ledger_version=ledger_version+1,updated_at=NOW()
        WHERE room_id=:room AND user_id=:owner
        """).param("room",room).param("owner",owner).param("cash",Math.max(0,cash)).param("debt",cash<0?Math.negateExact(cash):0L).param("pnl",pnl).update()!=1)throw new IllegalStateException("BASKET_WALLET_UPDATE_FAILED");}
    private static CustomerMindFnoPaperCycleService.CycleResult result(Instant at,UUID room,String status,String reason,String strategy,UUID id,Long pnl,Long cash){return result(at,room,status,reason,"NONE",strategy,id,pnl,cash);}
    private static CustomerMindFnoPaperCycleService.CycleResult result(Instant at,UUID room,String status,String reason,String action,String strategy,UUID id,Long pnl,Long cash){
        return new CustomerMindFnoPaperCycleService.CycleResult("mind.fno-basket-paper.v1",at,room,status,reason,action,strategy,null,id,pnl,cash,null,null,false);
    }
}
