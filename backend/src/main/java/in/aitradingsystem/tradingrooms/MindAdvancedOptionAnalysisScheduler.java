package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.mind.MindEngineObservationStore;
import in.aitradingsystem.mind.MindEngineObservationStore.Observation;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Evaluates listed option structures against source-authorized market evidence, independently of accounts. */
@Component
@ConditionalOnProperty(name="app.mind.advanced-option-analysis.enabled",havingValue="true",matchIfMissing=true)
public class MindAdvancedOptionAnalysisScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MindAdvancedOptionAnalysisScheduler.class);
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final String NIFTY=FnoLongOptionCrossoverV1.UNDERLYING;
    private final CustomerMindFnoResearchController research;
    private final CustomerFnoDiscoveryController discovery;
    private final UpstoxAnalyticsSource source;
    private final ObjectProvider<FnoIvRankResearchService> ivRank;
    private final MarketSessionCalendar calendar;
    private final MindEngineObservationStore store;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final List<String> underlyings;
    private final Map<String,DailyRegime> daily=new HashMap<>();
    private int quoteUniverseCursor;
    @Value("${minttick.upstox-fno.auto-expand-discover-universe:false}") private boolean expandResearchUniverse=false;
    @Value("${minttick.owner-feed.user-id:}") private String ownerId="";
    private MindOptionOwnedEquity ownedEquity;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setOwnedEquity(MindOptionOwnedEquity ownedEquity){this.ownedEquity=ownedEquity;}
    /** Index options only by default; owned-stock option research is opt-in. */
    @Value("${app.mind.advanced-option-analysis.include-owned-equity:false}") private boolean includeOwnedEquity=false;
    private List<String> scanKeys(Map<String,List<LocalDate>> coverage){
        var keys=new LinkedHashSet<>(underlyings);
        if(includeOwnedEquity&&ownedEquity!=null)try{
            for(var key:ownedEquity.underlyings(UUID.fromString(ownerId))){
                if(keys.size()>=12)break;
                keys.add(key);
            }
        }catch(RuntimeException unavailable){/* No invented equity holdings. */}
        if(!expandResearchUniverse)return List.copyOf(keys);
        // Reserve configured engines and rotate across dynamically observable underlyings.
        var others=coverage.keySet().stream().filter(k->!keys.contains(k)).sorted().toList();
        int take=Math.min(Math.max(0,12-keys.size()),others.size());
        for(int i=0;i<take;i++)keys.add(others.get(Math.floorMod(quoteUniverseCursor+i,others.size())));
        if(take>0)quoteUniverseCursor=Math.floorMod(quoteUniverseCursor+take,others.size());
        return List.copyOf(keys);
    }
    private record DailyRegime(LocalDate session,CustomerMindFnoResearchController.BasketRegime result){}
    public MindAdvancedOptionAnalysisScheduler(CustomerMindFnoResearchController research,CustomerFnoDiscoveryController discovery,
        UpstoxAnalyticsSource source,ObjectProvider<FnoIvRankResearchService> ivRank,MarketSessionCalendar calendar,
        MindEngineObservationStore store,JdbcClient jdbc,Clock clock,
        @Value("${app.mind.advanced-option-analysis.underlyings:NSE_INDEX|Nifty Bank}") String extra){
        this.research=research;this.discovery=discovery;this.source=source;this.ivRank=ivRank;this.calendar=calendar;
        this.store=store;this.jdbc=jdbc;this.clock=clock;
        var keys=new LinkedHashSet<String>();keys.add(NIFTY);
        for(String s:extra.split(",")){
            var key=s.strip();
            if(key.matches("((NSE|BSE)_INDEX\\|[A-Za-z0-9 ._-]{1,80}|(NSE|BSE)_EQ\\|[A-Z0-9]{12})"))keys.add(key);
            if(keys.size()>=8)break;
        }
        underlyings=List.copyOf(keys);
    }
    @Scheduled(fixedDelayString="${app.mind.advanced-option-analysis.interval-ms:300000}",initialDelayString="75000")
    public synchronized void analyze(){
        Instant now=clock.instant();
        if(!calendar.isInsideFnoSession(now))return;
        Instant cycle=now.truncatedTo(ChronoUnit.MINUTES);
        Optional<Map<String,List<LocalDate>>> coverage;
        try{coverage=discovery.internalResearchQuoteCoverage();if(coverage==null)coverage=Optional.empty();}
        catch(RuntimeException unavailable){coverage=Optional.empty();}
        for(var key:scanKeys(coverage.orElse(Map.of())))for(boolean intraday:List.of(true,false)){
            if(!calendar.isInsideFnoSession(clock.instant()))break;
            String engine=intraday?"OPTIONS_INTRADAY":"OPTIONS_POSITIONAL";
            List<Observation> rows;
            try { rows=evaluate(key,engine,intraday,cycle,coverage); }
            catch(RuntimeException ex) {
                rows=all(engine,cycle,key,"BLOCKED","OPTION_ANALYSIS_SOURCE_UNAVAILABLE");
            }
            // Persist each completed underlying/horizon independently, rather than losing the
            // entire scan when a later provider call stalls or the process restarts.
            store.append(rows);
            LOG.info("Mind option analysis {} {}: {} observations, {} candidates, {} blocked",engine,key,rows.size(),
                rows.stream().filter(o->"RESEARCH_CANDIDATE".equals(o.status())).count(),
                rows.stream().filter(o->"BLOCKED".equals(o.status())).count());
        }
    }
    /** Completed-session directional preparation only, separate from executable observations.
     * No option price, expiry, contract, or order is inferred from underlying daily bars. */
    @Scheduled(fixedDelayString="${app.mind.option-preparation.interval-ms:3600000}",initialDelayString="120000")
    public synchronized void prepareClosedSession(){
        Instant now=clock.instant();
        if(calendar.isInsideFnoSession(now))return;
        var cap=discovery.internalCapability();
        if(cap==null||!cap.sourceReady()||!cap.displayRightsVerified()||!cap.contractDiscoveryVerified())return;
        for(var key:underlyings){
            if(calendar.isInsideFnoSession(clock.instant()))return;
            var state="WATCHLIST_ONLY";
            String regime="UNCLASSIFIED"; Instant bar=null; long hypotheses=0;
            try{
                var result=dailyRegime(key,clock.instant());
                regime=result.kind(); bar=result.bar();
                final String kind=regime;
                hypotheses=MindOptionPreparedHypotheses.forRegime(kind).size();
                if(hypotheses==0)state="NO_REGIME_MATCH";
            }catch(RuntimeException unavailable){state="DAILY_BARS_UNAVAILABLE";}
            var at=clock.instant();
            jdbc.sql("""
                INSERT INTO mind_option_preparation(underlying,regime,bar_at,prepared_at,hypotheses,state)
                VALUES(:key,:regime,:bar,:at,:count,:state)
                ON CONFLICT(underlying) DO UPDATE SET regime=EXCLUDED.regime,bar_at=EXCLUDED.bar_at,
                    prepared_at=EXCLUDED.prepared_at,hypotheses=EXCLUDED.hypotheses,state=EXCLUDED.state
                """).param("key",key).param("regime",regime)
                .param("bar",bar==null?null:bar.atOffset(ZoneOffset.UTC),java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("at",java.sql.Timestamp.from(at)).param("count",hypotheses).param("state",state).update();
        }
    }
    private List<Observation> evaluate(String key,String engine,boolean intraday,Instant cycle,Optional<Map<String,List<LocalDate>>> coverage){
        Instant now=clock.instant();
        var cap=discovery.internalCapability();
        if(cap==null||!cap.sourceReady()||!cap.displayRightsVerified()||!cap.contractDiscoveryVerified())
            return all(engine,cycle,key,"BLOCKED","OPTION_RESEARCH_SOURCE_RIGHTS_UNVERIFIED");
        if(coverage.isPresent()&&!coverage.get().containsKey(key))return all(engine,cycle,key,"BLOCKED","OPTIONS_NO_FRESH_STREAMING_EXPIRY");
        var listing=discovery.internalExpiries(key);
        if(listing==null||!"VERIFIED".equals(listing.status())||listing.expiries()==null||!key.equals(listing.underlyingKey()))
            return all(engine,cycle,key,"BLOCKED","LISTED_OPTION_EXPIRIES_UNAVAILABLE");
        LocalDate today=now.atZone(IST).toLocalDate();
        final CustomerMindFnoResearchController.BasketRegime regime;
        try { regime=intraday?research.analysisIntradayRegime(key,now):dailyRegime(key,now); }
        catch(RuntimeException barsUnavailable){return all(engine,cycle,key,"BLOCKED",intraday?"INTRADAY_BARS_UNAVAILABLE":"POSITIONAL_DAILY_BARS_UNAVAILABLE");}
        var observable=coverage.isPresent()?listing.expiries().stream()
            .filter(coverage.get().getOrDefault(key,List.of())::contains).toList():listing.expiries();
        if(coverage.isPresent()&&observable.isEmpty())return all(engine,cycle,key,"BLOCKED","OPTIONS_NO_FRESH_STREAMING_EXPIRY");
        var expiries=MindOptionExpiryIntelligence.shortlist(observable,today,intraday,MindOptionStrategyResearch.stock(key));
        if(expiries.isEmpty())return all(engine,cycle,key,"BLOCKED","HORIZON_EXPIRY_UNAVAILABLE");
        if(regime.anchor()==null||regime.bar()==null||"UNCLASSIFIED".equals(regime.kind()))
            return all(engine,cycle,key,"BLOCKED","MARKET_REGIME_UNVERIFIED");
        var context=NIFTY.equals(key)&&ivRank.getIfAvailable()!=null?ivRank.getIfAvailable().context(clock.instant()):null;
        List<MindOptionEventGate.Event> events=MindOptionEventGate.load(jdbc,now,45);
        var rows=new ArrayList<Observation>();
        // Share each actual expiry chain among all strategy hypotheses. Cross-expiry
        // structures must not start on same-day expiry (same rule as PAPER execution).
        Map<LocalDate,CustomerPaperFnoMarketController.Market> chains=new HashMap<>();
        Set<LocalDate> attempted=new HashSet<>();
        for(var id:MindOptionStrategyResearch.STRATEGIES){
            String status="NO_TRADE",reason="REGIME_NOT_MATCHED: "+regime.kind();
            String optionPlan=null;
            boolean cross=MindOptionStrategyResearch.crossExpiry(id);
            boolean ivReversal=MindOptionIvRankExecution.ID.equals(id);
            boolean overlay=MindOptionStrategyResearch.CONTEXT.contains(id),eventTrade=MindOptionEventForward.ID.equals(id);
            String ivRegime=ivReversal?MindOptionIvRankExecution.regime(context,clock.instant()):null;
            String eventStrategy=MindOptionIvRankExecution.HIGH.equals(ivRegime)?"strategy.STR-196":id;
            var tenors=MindOptionExpiryIntelligence.tenors(expiries,today,cross);
            if(overlay&&!MindOptionOwnedEquity.eligible(id,key.startsWith("NSE_EQ|"),!intraday,regime.kind())){
                status="BLOCKED";reason="OWNED_EQUITY_POSITIONAL_REGIME_REQUIRED";
            }
            else if(intraday&&MindOptionExitPolicy.SINGLE_LONG.contains(id)&&!NIFTY.equals(key)
                &&MindOptionStrategyResearch.matches(id,regime.kind())){
                // The trend entry lost on other indices in the Dec 2024 to Dec 2026 replay after costs.
                reason="BOUGHT_OPTION_NIFTY_ONLY_BY_REPLAY";
            }
            else if(ivReversal&&ivRegime==null){status=context==null||context.rank()==null?"BLOCKED":"NO_TRADE";reason=context==null||context.rank()==null?"IV_RANK_UNAVAILABLE":"IV_RANK_NO_VERIFIED_REVERSAL";}
            else if(ivReversal||overlay||eventTrade||MindOptionStrategyResearch.matches(id,regime.kind())){
                if(MindOptionStrategyResearch.stock(key)&&Set.of("strategy.STR-190","strategy.STR-194","strategy.STR-195","strategy.STR-191").contains(id)){
                    status="BLOCKED";reason="STOCK_PHYSICAL_DELIVERY_CONTEXT_REQUIRED";
                }else if(tenors.isEmpty()){
                    status="BLOCKED";reason=cross?"FAR_EXPIRY_UNAVAILABLE":"HORIZON_EXPIRY_UNAVAILABLE";
                }else{
                    var qualified=new ArrayList<MindOptionExpiryIntelligence.Ranked<ExpiryEvaluation>>();
                    var rejected=new LinkedHashMap<String,Integer>();
                    for(var tenor:tenors){
                        try{
                            LocalDate nearDate=tenor.near();
                            var selectedEvent=eventTrade?MindOptionEventForward.select(key,intraday,nearDate,clock.instant(),context,events,calendar):null;
                            if(eventTrade&&selectedEvent==null){
                                rejected.merge("VOL_CRUSH_NO_VERIFIED_PRE_EVENT_SETUP",1,Integer::sum);continue;
                            }
                            if(MindOptionEventGate.blocking(eventStrategy,key,today,nearDate,events)!=null
                                    ||cross&&MindOptionEventGate.blocking(eventStrategy,key,today,tenor.far(),events)!=null){
                                rejected.merge("ATTESTED_EVENT_RISK_WINDOW",1,Integer::sum);continue;
                            }
                            var near=expiryMarket(key,nearDate,chains,attempted);
                            var far=cross?expiryMarket(key,tenor.far(),chains,attempted):null;
                            Instant at=clock.instant();
                            var parts=cross?FnoBasketPlan.crossExpiry(id,near.strikes(),far.strikes(),regime.anchor()):
                                ivReversal?MindOptionIvRankExecution.select(ivRegime,near.strikes(),regime.anchor(),at):FnoBasketPlan.selectIntelligent(id,near.strikes(),regime.anchor(),at);
                            var nearIntel=MindOptionIntelligence.inspect(near,regime.anchor(),context,at);
                            var farIntel=cross?MindOptionIntelligence.inspect(far,regime.anchor(),context,at):null;
                            var decision=MindOptionIntelligence.qualifyResearch(id,parts,at,nearIntel,farIntel);
                            if(!decision.eligible()){
                                rejected.merge(decision.reason(),1,Integer::sum);continue;
                            }
                            var plan=optionPlan(parts,near,far,regime.anchor(),at);
                            if(eventTrade){
                                if(!MindOptionEventForward.shape(parts,near.underlyingReferenceSpot()))throw new IllegalStateException("EVENT_SHAPE_INVALID");
                                plan=MindOptionEventForward.attach(plan,selectedEvent,context);
                            }
                            qualified.add(new MindOptionExpiryIntelligence.Ranked<>(tenor,
                                MindOptionExpiryIntelligence.quality(parts),new ExpiryEvaluation(parts,nearIntel,farIntel,plan)));
                        }catch(RuntimeException unavailable){
                            rejected.merge("OPTION_CHAIN_OR_GREEKS_UNAVAILABLE",1,Integer::sum);
                        }
                    }
                    // A slow chain request must never make an earlier, now-stale quote executable.
                    var at=clock.instant();
                    var fresh=qualified.stream().filter(c->MindOptionIntelligence.qualifyResearch(id,c.value().parts(),at,
                        c.value().near(),c.value().far()).eligible()).sorted(MindOptionExpiryIntelligence.ranking(intraday)).toList();
                    if(qualified.size()>fresh.size())rejected.merge("OPTIONS_EXPIRY_QUOTES_STALE",qualified.size()-fresh.size(),Integer::sum);
                    if(fresh.isEmpty()){
                        status=rejected.size()==1&&rejected.containsKey("ATTESTED_EVENT_RISK_WINDOW")?"NO_TRADE":"BLOCKED";
                        reason=rejected.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                            .orElse("OPTIONS_EXPIRY_NO_QUALIFIED_CANDIDATE")+" | Expiries checked: "+tenors.size();
                    }else{
                        var best=fresh.getFirst();
                        status="RESEARCH_CANDIDATE";
                        optionPlan=expiryAudit(best,tenors.size(),fresh.size(),today,rejected);
                        reason=(eventTrade?"EVENT_PREMIUM":ivReversal?ivRegime:regime.kind())+
                            " | OPTIONS_INTELLIGENCE_QUALIFIED | Near expiry: "+best.tenor().near()+
                            (cross?" | Far expiry: "+best.tenor().far():"")+" | Qualified: "+fresh.size()+"/"+tenors.size()+
                            " | Event coverage: operator-attested only";
                    }
                }
            }
            var observation=receipt(engine,cycle,key,id,status,reason,regime.bar());
            rows.add(new Observation(observation.engine(),observation.cycleAt(),observation.evaluatedAt(),
                observation.symbol(),observation.strategy(),observation.status(),observation.signal(),observation.reason(),
                observation.source(),observation.barAt(),observation.revision(),optionPlan));
        }
        return rows;
    }
    private record ExpiryEvaluation(List<FnoBasketPlan.Part> parts,MindOptionIntelligence.Snapshot near,
        MindOptionIntelligence.Snapshot far,String plan){}
    private CustomerPaperFnoMarketController.Market expiryMarket(String key,LocalDate date,
            Map<LocalDate,CustomerPaperFnoMarketController.Market> chains,Set<LocalDate> attempted){
        if(attempted.add(date)){
            var market=discovery.internalResearchMarket(key,date);
            if(market!=null&&key.equals(market.underlyingKey())&&date.equals(market.expiry()))chains.put(date,market);
        }
        var market=chains.get(date);
        if(market==null)throw new IllegalStateException("Listed expiry source unavailable");
        return market;
    }
    private static String expiryAudit(MindOptionExpiryIntelligence.Ranked<ExpiryEvaluation> best,int checked,int qualified,
            LocalDate today,Map<String,Integer> rejected){
        var om=new com.fasterxml.jackson.databind.ObjectMapper();
        var json=(com.fasterxml.jackson.databind.node.ObjectNode)MindOptionForwardPlan.parse(best.value().plan());
        var audit=json.putObject("expirySelection");
        audit.put("method","QUALIFIED_RELATIVE_SPREAD_DEPTH_V1");
        audit.put("compared",checked);audit.put("qualified",qualified);
        audit.put("nearExpiry",best.tenor().near().toString());
        audit.put("nearDte",ChronoUnit.DAYS.between(today,best.tenor().near()));
        if(best.tenor().far()!=null){
            audit.put("farExpiry",best.tenor().far().toString());
            audit.put("farDte",ChronoUnit.DAYS.between(today,best.tenor().far()));
        }
        audit.put("relativeSpread",best.quality().relativeSpread());
        audit.put("depthCoverage",best.quality().depthCoverage());
        audit.set("rejections",om.valueToTree(rejected));
        return json.toString();
    }
    static String optionPlan(List<FnoBasketPlan.Part> parts,CustomerPaperFnoMarketController.Market near,
            CustomerPaperFnoMarketController.Market far,BigDecimal anchor,Instant at){
        var json=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        json.put("anchor",anchor);json.put("quoteEvaluatedAt",at.toString());
        var legs=json.putArray("legs");
        BigDecimal premium=BigDecimal.ZERO;
        for(var part:parts){
            var leg=part.leg();
            boolean inNear=containsContract(near,leg.instrumentKey()),inFar=containsContract(far,leg.instrumentKey());
            if(inNear==inFar)throw new IllegalArgumentException("Unverified leg expiry");
            var row=legs.addObject();
            row.put("instrumentKey",leg.instrumentKey());row.put("symbol",leg.tradingSymbol());
            row.put("optionType",leg.side());row.put("side",part.lots()>0?"BUY":"SELL");
            row.put("lots",Math.abs(part.lots()));row.put("lotSize",leg.lotSize());
            row.put("strike",part.strike());row.put("expiry",(inNear?near:far).expiry().toString());
            row.put("bid",leg.bid());row.put("ask",leg.ask());
            row.put("quoteAt",leg.exchangeAt().toString());
            var price=part.lots()>0?leg.ask():leg.bid();
            premium=premium.add(price.multiply(BigDecimal.valueOf((long)part.lots()*leg.lotSize())));
        }
        json.put("indicativeNetDebit",premium);
        return json.toString();
    }
    private static boolean containsContract(CustomerPaperFnoMarketController.Market market,String key){
        return market!=null&&market.strikes()!=null&&market.strikes().stream().anyMatch(s->
            s.call()!=null&&key.equals(s.call().instrumentKey())||s.put()!=null&&key.equals(s.put().instrumentKey()));
    }
    private List<Observation> all(String engine,Instant cycle,String key,String status,String reason){
        return MindOptionStrategyResearch.STRATEGIES.stream().map(id->receipt(engine,cycle,key,id,status,reason,null)).toList();
    }
    private Observation receipt(String engine,Instant cycle,String key,String id,String status,String reason,Instant bar){
        return new Observation(engine,cycle,clock.instant(),key,id,status,"RESEARCH_CANDIDATE".equals(status)?"STRUCTURE_SETUP":"NONE",
            reason,"UPSTOX_RESEARCH",bar,"option-structure-analysis-expiry-v2");
    }
    private CustomerMindFnoResearchController.BasketRegime dailyRegime(String key,Instant now){
        var today=now.atZone(IST).toLocalDate();
        var sessions=new ArrayList<LocalDate>();
        var todaySession=calendar.session(today);
        int first=todaySession!=null&&todaySession.tradingDay()&&!now.isBefore(todaySession.close().toInstant())?0:1;
        for(int i=first;i<=40&&sessions.size()<12;i++){
            var date=today.minusDays(i);if(calendar.isTradingDay(date))sessions.add(date);
        }
        if(sessions.size()!=12)throw new IllegalStateException("Daily sessions unavailable");
        Collections.reverse(sessions);
        var latest=sessions.getLast();var cached=daily.get(key);
        if(cached!=null&&cached.session().equals(latest))return cached.result();
        var bars=source.historicalOptionUnderlyingDailyCandles(key,sessions.getFirst(),latest);
        var closes=new HashMap<LocalDate,BigDecimal>();
        for(var b:bars){
            var date=b.time().atZone(IST).toLocalDate();
            if(!sessions.contains(date))continue;
            if(b.close()==null||b.close().signum()<=0||closes.putIfAbsent(date,b.close())!=null)
                throw new IllegalStateException("Daily bars invalid");
        }
        if(closes.size()!=sessions.size())throw new IllegalStateException("Daily bars incomplete");
        var prices=sessions.stream().map(closes::get).toList();
        var result=new CustomerMindFnoResearchController.BasketRegime(classifyDaily(prices),
            calendar.session(latest).close().toInstant(),prices.getLast());
        daily.put(key,new DailyRegime(latest,result));
        return result;
    }
    /** Deliberately separate daily-scale heuristics, never intraday thresholds reused overnight. */
    static String classifyDaily(List<BigDecimal> values){
        if(values.size()!=12||values.stream().anyMatch(v->v==null||v.signum()<=0))return "UNCLASSIFIED";
        var first=values.getFirst();var move=values.getLast().subtract(first);
        var range=Collections.max(values).subtract(Collections.min(values));
        var mc=MathContext.DECIMAL64;
        if(range.divide(first,mc).compareTo(new BigDecimal("0.015"))<=0)return "RANGE";
        BigDecimal travel=BigDecimal.ZERO;
        for(int i=1;i<values.size();i++)travel=travel.add(values.get(i).subtract(values.get(i-1)).abs());
        if(travel.signum()>0&&move.abs().divide(first,mc).compareTo(new BigDecimal("0.025"))>=0
            &&move.abs().divide(travel,mc).compareTo(new BigDecimal("0.60"))>=0)
            return move.signum()>0?"TREND_UP":"TREND_DOWN";
        var old=values.subList(0,6);var recent=values.subList(6,12);
        var oldRange=Collections.max(old).subtract(Collections.min(old));
        var recentRange=Collections.max(recent).subtract(Collections.min(recent));
        if(recentRange.compareTo(oldRange.multiply(BigDecimal.valueOf(2)))>=0&&
            recentRange.divide(first,mc).compareTo(new BigDecimal("0.025"))>=0)return "EXPANSION";
        // A smaller but steady move is still a direction; 1.5% meets the sideways rule below.
        if(travel.signum()>0&&move.abs().divide(first,mc).compareTo(new BigDecimal("0.015"))>0
            &&move.abs().divide(travel,mc).compareTo(new BigDecimal("0.35"))>0)
            return move.signum()>0?"TREND_UP":"TREND_DOWN";
        // Two-way movement that ends near where it began is sideways even when wider than 1.5%.
        // Uncalibrated PAPER hypothesis, like the thresholds above.
        if(range.divide(first,mc).compareTo(new BigDecimal("0.04"))<=0&&travel.signum()>0
            &&move.abs().divide(first,mc).compareTo(new BigDecimal("0.015"))<=0
            &&move.abs().divide(travel,mc).compareTo(new BigDecimal("0.35"))<=0)return "RANGE";
        return "UNCLASSIFIED";
    }
}
