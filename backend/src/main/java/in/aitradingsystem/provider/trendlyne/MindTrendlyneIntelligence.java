package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Local, account-independent evidence layer. Never changes original research observations,
 * calls a broker, or treats post-observation data as evidence available at signal time. */
@Service
public class MindTrendlyneIntelligence {
    static final List<String> ENGINES=List.of("EQUITY_INTRADAY","EQUITY_SWING","EQUITY_POSITIONAL",
        "OPTIONS_INTRADAY","OPTIONS_POSITIONAL","FUTURES_INTRADAY","FUTURES_POSITIONAL","MULTIBAGGER");
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final JdbcTemplate jdbc;
    private final TrendlyneStockSnapshotService snapshots;
    private final TrendlyneCategoryResearchService categories;
    private final TrendlynePersonalQuotaGateway gateway;
    private final GoldenSourceRightsRepository rights;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final int categoryBudget;
    public MindTrendlyneIntelligence(JdbcTemplate jdbc,TrendlyneStockSnapshotService snapshots,
            TrendlyneCategoryResearchService categories,TrendlynePersonalQuotaGateway gateway,
            GoldenSourceRightsRepository rights,MarketSessionCalendar calendar,Clock clock,
            @Value("${app.trendlyne.intelligence.category-calls-per-session:2}") int categoryBudget){
        this.jdbc=jdbc;this.snapshots=snapshots;this.categories=categories;this.gateway=gateway;
        this.rights=rights;this.calendar=calendar;this.clock=clock;this.categoryBudget=Math.max(0,Math.min(2,categoryBudget));
    }
    public record Input(String engine,String symbol,String strategy,Instant observedAt){}
    public record Assessment(String engine,String symbol,String strategy,Instant observedAt,Instant assessedAt,
            String effect,String reason,LocalDate providerAsOf,Instant acquiredAt){}
    public record Coverage(String engine,long assessed,long supports,long neutral,long caution,long missing,long contextOnly){}
    public record CategoryState(String category,String domain,String state,String subject,Instant attemptedAt,
            Instant acquiredAt,boolean partial,int rowCount){}
    public record OutcomeComparison(String effect,long samples,long positive,java.math.BigDecimal meanPercent){}
    public record Summary(String contractVersion,boolean readOnly,Instant asOf,List<Coverage> engines,
            List<Assessment> assessments,List<CategoryState> categories,List<OutcomeComparison> outcomes,String comparisonState){}
    record CategorySpec(TrendlyneCategoryResearchService.Category category,String domain){}
    static final List<CategorySpec> SPECS=List.of(
        new CategorySpec(TrendlyneCategoryResearchService.Category.OVERVIEW,"stock_parameters"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.TECHNICAL,"technicals"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.NEWS,"news"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.EVENTS,"corporate_events"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.SHAREHOLDING,"ownership"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.INSIDER,"ownership"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.BULK_BLOCK,"ownership"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.INDEX_UNDERLYING,"market_intelligence"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.DOCUMENTS,"documents"),
        new CategorySpec(TrendlyneCategoryResearchService.Category.SEMANTIC_STOCKS,"stock_parameters"));
    static boolean stockEngine(String engine){return engine.startsWith("EQUITY_")||"MULTIBAGGER".equals(engine);}
    static TrendlyneResearchVerdict.Horizon horizon(String engine){
        return switch(engine){
            case "EQUITY_INTRADAY" -> TrendlyneResearchVerdict.Horizon.INTRADAY;
            case "EQUITY_SWING" -> TrendlyneResearchVerdict.Horizon.SWING;
            case "EQUITY_POSITIONAL" -> TrendlyneResearchVerdict.Horizon.POSITIONAL;
            case "MULTIBAGGER" -> TrendlyneResearchVerdict.Horizon.MULTIBAGGER;
            default -> throw new IllegalArgumentException("No stock horizon");
        };
    }
    static Assessment assess(Input in,TrendlyneStockSnapshotService.Snapshot snap,Instant now){
        if(!stockEngine(in.engine()))return result(in,now,"CONTEXT_ONLY",
            "Derivative research uses exchange quotes and Greeks; no verified issuer-specific Trendlyne mapping for this observation.",null,null);
        if(snap==null||snap.acquiredAt()==null||snap.providerAsOf()==null)
            return result(in,now,"MISSING","No stored dated Trendlyne stock evidence.",null,null);
        if(snap.acquiredAt().isAfter(in.observedAt())||in.observedAt().isAfter(now))
            return result(in,now,"MISSING","Evidence acquired after the observation; not usable for point-in-time comparison.",null,null);
        var verdict=TrendlyneResearchVerdict.evaluate(horizon(in.engine()),snap.metrics(),snap.providerAsOf(),
            in.observedAt().atZone(IST).toLocalDate());
        String reason=String.join(" | ",verdict.reasons());
        if(!verdict.missing().isEmpty())reason+=" | Missing: "+String.join(", ",verdict.missing());
        return result(in,now,verdict.effect().name(),reason,snap.providerAsOf(),snap.acquiredAt());
    }
    static Assessment derivativeContext(Input in,TrendlyneCategoryResearchService.Receipt market,Instant now){
        if(market!=null && market.acquiredAt()!=null && hasFreshIndexTimestamp(market,in.observedAt()) && !market.acquiredAt().isAfter(in.observedAt())
            && in.observedAt().isBefore(market.acquiredAt().plus(Duration.ofMinutes(5)))
            && (in.symbol().equals("NIFTY")||in.symbol().equals("NSE_INDEX|Nifty 50"))){
            // Only describe receipt availability. Do not infer bullish/bearish sentiment from PCR.
            return result(in,now,"CONTEXT_ONLY","Verified NIFTY market context acquired before observation; no directional Trendlyne verdict.",
                null,market.acquiredAt());
        }
        return assess(in,null,now);
    }
    private static boolean hasFreshIndexTimestamp(TrendlyneCategoryResearchService.Receipt receipt,Instant observed){
        for(var node:receipt.tables().values()){
            if(!node.isObject()||!node.path("updated").isTextual())continue;
            try{
                Instant timestamp=OffsetDateTime.parse(node.path("updated").asText()).toInstant();
                if(!timestamp.isAfter(observed)&&timestamp.isAfter(observed.minus(Duration.ofMinutes(5))))return true;
            }catch(DateTimeException ignored){ }
        }
        return false;
    }
    static Assessment result(Input in,Instant now,String effect,String reason,LocalDate date,Instant acquired){
        return new Assessment(in.engine(),in.symbol(),in.strategy(),in.observedAt(),now,effect,reason,date,acquired);
    }
    private List<Input> inputs(Instant now){
        var out=new ArrayList<Input>();
        for(String engine:ENGINES)out.addAll(jdbc.query("""
            SELECT engine,symbol,COALESCE(strategy,'UNATTRIBUTED'),evaluated_at
            FROM mind_analysis_observations o
            WHERE engine=? AND status='RESEARCH_CANDIDATE' AND evaluated_at>=? AND evaluated_at<=?
              AND NOT EXISTS(SELECT 1 FROM mind_trendlyne_assessment a WHERE a.engine=o.engine
                AND a.symbol=o.symbol AND a.strategy=COALESCE(o.strategy,'UNATTRIBUTED') AND a.observation_at=o.evaluated_at)
            ORDER BY evaluated_at DESC,symbol,strategy LIMIT 40
            """,(rs,n)->new Input(rs.getString(1),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()),
            engine,Timestamp.from(now.minus(Duration.ofDays(7))),Timestamp.from(now)));
        return out;
    }
    @Scheduled(fixedDelayString="${app.trendlyne.intelligence.assessment-interval-ms:300000}",initialDelayString="150000")
    public void assessRecent(){
        Instant now=clock.instant();
        if(!calendar.isTradingDay(now.atZone(IST).toLocalDate())||!snapshots.permitted())return;
        var inputs=inputs(now);
        if(inputs.isEmpty())return;
        var codes=inputs.stream().filter(i->stockEngine(i.engine())).map(i->TrendlyneStockSnapshotService.code(i.symbol()))
            .filter(Objects::nonNull).distinct().toList();
        var data=snapshots.snapshots(codes);
        var market=allowed("market_intelligence",now)?categories.cachedResearch(
            TrendlyneCategoryResearchService.Category.INDEX_UNDERLYING,"NIFTY"):null;
        var rows=inputs.stream().map(i->stockEngine(i.engine())
            ?assess(i,data.get(TrendlyneStockSnapshotService.code(i.symbol())),now)
            :derivativeContext(i,market,now)).toList();
        jdbc.batchUpdate("""
            INSERT INTO mind_trendlyne_assessment(engine,symbol,strategy,observation_at,assessed_at,effect,reason,provider_as_of,acquired_at)
            VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """,rows,100,(ps,r)->{
            ps.setString(1,r.engine());ps.setString(2,r.symbol());ps.setString(3,r.strategy());
            ps.setTimestamp(4,Timestamp.from(r.observedAt()));ps.setTimestamp(5,Timestamp.from(r.assessedAt()));
            ps.setString(6,r.effect());ps.setString(7,r.reason());ps.setObject(8,r.providerAsOf());
            ps.setTimestamp(9,r.acquiredAt()==null?null:Timestamp.from(r.acquiredAt()));
        });
    }
    private boolean allowed(String domain,Instant now){
        return rights.isPermitted("TRENDLYNE",domain,GoldenSourceRightsRepository.Use.MODEL_INFERENCE,now)
            && rights.isPermitted("TRENDLYNE",domain,GoldenSourceRightsRepository.Use.END_USER_DISPLAY,now);
    }
    /** Two bounded calls per exchange session at most. No repeated probes of known PRO restrictions.
     * Persist only attempt metadata; raw category content stays inside the existing short-lived cache. */
    @Scheduled(cron="0 50 8 * * MON-FRI",zone="Asia/Kolkata")
    public void refreshCategories(){
        Instant now=clock.instant();
        if(categoryBudget==0||!calendar.isTradingDay(now.atZone(IST).toLocalDate()))return;
        var status=gateway.status();
        if(!status.enabled()||!status.providerConnectivityVerified()||status.remainingLocalCalls()==null)return;
        var candidates=jdbc.queryForList("""
            SELECT DISTINCT symbol FROM mind_analysis_observations
            WHERE engine IN ('EQUITY_INTRADAY','EQUITY_SWING','EQUITY_POSITIONAL','MULTIBAGGER')
              AND status='RESEARCH_CANDIDATE' AND evaluated_at>=? AND evaluated_at<=?
            ORDER BY symbol LIMIT 30
            """,String.class,Timestamp.from(now.minus(Duration.ofDays(7))),Timestamp.from(now));
        var codes=candidates.stream().map(TrendlyneStockSnapshotService::code).filter(Objects::nonNull).distinct().toList();
        int remaining=Math.min(categoryBudget,Math.max(0,status.remainingLocalCalls()-3));
        if(remaining==0)return;
        var jobs=new ArrayList<Map.Entry<CategorySpec,String>>();
        for(var spec:SPECS){
            if(!allowed(spec.domain(),now))continue;
            if(spec.category()==TrendlyneCategoryResearchService.Category.INDEX_UNDERLYING)jobs.add(Map.entry(spec,"NIFTY"));
            else if(spec.category()!=TrendlyneCategoryResearchService.Category.DOCUMENTS
                    &&spec.category()!=TrendlyneCategoryResearchService.Category.SEMANTIC_STOCKS)
                for(String code:codes)jobs.add(Map.entry(spec,code));
        }
        var attempts=jdbc.query("SELECT category,subject,attempted_at,state FROM mind_trendlyne_category_attempt",
            (rs,n)->Map.entry(rs.getString(1)+":"+rs.getString(2),"PLAN_RESTRICTED".equals(rs.getString(4))?Instant.MAX:rs.getTimestamp(3).toInstant()));
        var last=new HashMap<String,Instant>();attempts.forEach(e->last.put(e.getKey(),e.getValue()));
        jobs.sort(Comparator.comparing(e->last.getOrDefault(e.getKey().category().name()+":"+e.getValue(),Instant.EPOCH)));
        // Reserve at most one of the existing daily category calls for broker consensus
        // so the overview is not starved by the other category/subject combinations.
        var consensus=jobs.stream().filter(e->e.getKey().category()==TrendlyneCategoryResearchService.Category.OVERVIEW)
            .filter(e->last.getOrDefault(e.getKey().category().name()+":"+e.getValue(),Instant.EPOCH)
                .isBefore(now.minus(Duration.ofDays(7)))).findFirst();
        consensus.ifPresent(e->{jobs.remove(e);jobs.addFirst(e);});

        for(var job:jobs){
            if(remaining==0)break;
            var spec=job.getKey();String subject=job.getValue();
            Instant previous=last.get(spec.category().name()+":"+subject);
            if(previous!=null&&previous.isAfter(now.minus(Duration.ofHours(20))))continue;
            remaining--;
            if(spec.category()==TrendlyneCategoryResearchService.Category.OVERVIEW){
                String state=snapshots.refreshBroker(subject);
                jdbc.update("""
                    INSERT INTO mind_trendlyne_category_attempt(category,subject,attempted_at,state,partial,row_count)
                    VALUES (?,?,?,?,false,0) ON CONFLICT(category,subject) DO UPDATE SET attempted_at=EXCLUDED.attempted_at,
                    state=EXCLUDED.state,acquired_at=NULL,partial=false,row_count=0
                    """,spec.category().name(),subject,Timestamp.from(now),state);
                continue;
            }
            var r=categories.research(spec.category(),subject);
            int count=r.tables().values().stream().mapToInt(n->n.isArray()?n.size():n.isObject()?1:0).sum();
            jdbc.update("""
                INSERT INTO mind_trendlyne_category_attempt(category,subject,attempted_at,state,acquired_at,partial,row_count)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(category,subject) DO UPDATE SET attempted_at=EXCLUDED.attempted_at,
                state=EXCLUDED.state,acquired_at=EXCLUDED.acquired_at,partial=EXCLUDED.partial,row_count=EXCLUDED.row_count
                """,spec.category().name(),subject,Timestamp.from(now),r.state(),
                r.acquiredAt()==null?null:Timestamp.from(r.acquiredAt()),r.partial(),count);
        }
    }
    record OutcomeInput(String engine,String symbol,String strategy,Instant observationAt,Instant assessedAt){}
    /** Prospective next-session price response, not a trade or a backtest: only assessments
     * recorded before the next session open qualify. No download and no guessed bars. */
    @Scheduled(cron="0 45 15 * * MON-FRI",zone="Asia/Kolkata")
    public void observeOutcomes(){
        Instant now=clock.instant();
        if(!snapshots.permitted()||!calendar.isTradingDay(now.atZone(IST).toLocalDate()))return;
        var pending=jdbc.query("""
            SELECT engine,symbol,strategy,observation_at,assessed_at FROM mind_trendlyne_assessment a
            WHERE engine IN ('EQUITY_SWING','EQUITY_POSITIONAL') AND effect IN ('SUPPORTS','NEUTRAL','CAUTION','MISSING')
              AND observation_at>=? AND observation_at<=?
              AND NOT EXISTS(SELECT 1 FROM mind_trendlyne_outcome o WHERE o.engine=a.engine AND o.symbol=a.symbol
                AND o.strategy=a.strategy AND o.observation_at=a.observation_at)
            ORDER BY observation_at DESC LIMIT 250
            """,(rs,n)->new OutcomeInput(rs.getString(1),rs.getString(2),rs.getString(3),
                rs.getTimestamp(4).toInstant(),rs.getTimestamp(5).toInstant()),
            Timestamp.from(now.minus(Duration.ofDays(14))),Timestamp.from(now));
        for(var r:pending){
            LocalDate session=nextSession(r.observationAt().atZone(IST).toLocalDate());
            if(session==null||!r.assessedAt().isBefore(session.atTime(9,15).atZone(IST).toInstant())
                ||now.isBefore(session.atTime(15,30).atZone(IST).toInstant()))continue;
            var bars=jdbc.query("""
                SELECT open_price,close_price FROM market_candle WHERE exchange='NSE' AND trading_symbol=?
                  AND interval='ONE_DAY' AND source='ANGEL_ONE_SMARTAPI' AND volume>0
                  AND candle_time>=? AND candle_time<?
                """,(rs,n)->new java.math.BigDecimal[]{rs.getBigDecimal(1),rs.getBigDecimal(2)},r.symbol(),
                Timestamp.from(session.atStartOfDay(IST).toInstant()),Timestamp.from(session.plusDays(1).atStartOfDay(IST).toInstant()));
            if(bars.size()!=1)continue;
            var b=bars.getFirst();if(b[0].signum()<=0||b[1].signum()<=0)continue;
            var pct=b[1].subtract(b[0]).multiply(java.math.BigDecimal.valueOf(100))
                .divide(b[0],6,java.math.RoundingMode.HALF_UP);
            jdbc.update("""
                INSERT INTO mind_trendlyne_outcome(engine,symbol,strategy,observation_at,session_date,measured_at,return_percent)
                VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,r.engine(),r.symbol(),r.strategy(),Timestamp.from(r.observationAt()),session,Timestamp.from(now),pct);
        }
    }
    private LocalDate nextSession(LocalDate day){
        for(int i=1;i<=15;i++){LocalDate date=day.plusDays(i);if(calendar.isTradingDay(date))return date;}
        return null;
    }
    public Summary summary(){
        Instant now=clock.instant();var coverage=new ArrayList<Coverage>();var rows=new ArrayList<Assessment>();
        boolean permitted=snapshots.permitted()&&allowed("stock_parameters",now);
        for(String engine:ENGINES){
            if(permitted){
                coverage.add(jdbc.queryForObject("""
                    SELECT count(*),count(*) FILTER(WHERE effect='SUPPORTS'),count(*) FILTER(WHERE effect='NEUTRAL'),
                      count(*) FILTER(WHERE effect='CAUTION'),count(*) FILTER(WHERE effect='MISSING'),
                      count(*) FILTER(WHERE effect='CONTEXT_ONLY')
                    FROM mind_trendlyne_assessment WHERE engine=? AND assessed_at>=?
                    """,(rs,n)->new Coverage(engine,rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getLong(5),rs.getLong(6)),
                    engine,Timestamp.from(now.minus(Duration.ofDays(7)))));
                rows.addAll(jdbc.query("""
                    SELECT engine,symbol,strategy,observation_at,assessed_at,effect,reason,provider_as_of,acquired_at
                    FROM mind_trendlyne_assessment WHERE engine=? AND assessed_at>=?
                    ORDER BY assessed_at DESC,observation_at DESC LIMIT 15
                    """,(rs,n)->new Assessment(rs.getString(1),rs.getString(2),rs.getString(3),
                    rs.getTimestamp(4).toInstant(),rs.getTimestamp(5).toInstant(),rs.getString(6),rs.getString(7),
                    rs.getObject(8,LocalDate.class),rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant()),
                    engine,Timestamp.from(now.minus(Duration.ofDays(7)))));
            }else coverage.add(new Coverage(engine,0,0,0,0,0,0));
        }
        var cat=new ArrayList<CategoryState>();
        for(var spec:SPECS){
            String name=spec.category().name();
            if(!allowed(spec.domain(),now)){cat.add(new CategoryState(name,spec.domain(),"SOURCE_USE_UNVERIFIED",null,null,null,false,0));continue;}
            var recent=jdbc.query("""
                SELECT subject,attempted_at,state,acquired_at,partial,row_count FROM mind_trendlyne_category_attempt
                WHERE category=? ORDER BY attempted_at DESC LIMIT 1
                """,(rs,n)->new CategoryState(name,spec.domain(),rs.getString(3),rs.getString(1),rs.getTimestamp(2).toInstant(),
                rs.getTimestamp(4)==null?null:rs.getTimestamp(4).toInstant(),rs.getBoolean(5),rs.getInt(6)),name);
            cat.add(recent.isEmpty()?new CategoryState(name,spec.domain(),"NOT_YET_VALIDATED",null,null,null,false,0):recent.getFirst());
        }
        for(String name:List.of("WEEKLY_OHLC","MONTHLY_OHLC","IPO","PORTFOLIO","WATCHLIST"))
            cat.add(new CategoryState(name,"provider_plan","KNOWN_PRO_RESTRICTION",null,null,null,false,0));
        var comparisons=permitted?jdbc.query("""
            SELECT a.effect,count(*),count(*) FILTER(WHERE o.return_percent>0),avg(o.return_percent)
            FROM mind_trendlyne_outcome o JOIN mind_trendlyne_assessment a USING(engine,symbol,strategy,observation_at)
            WHERE o.measured_at>=? GROUP BY a.effect ORDER BY a.effect
            """,(rs,n)->new OutcomeComparison(rs.getString(1),rs.getLong(2),rs.getLong(3),rs.getBigDecimal(4)),
            Timestamp.from(now.minus(Duration.ofDays(30)))):List.<OutcomeComparison>of();
        return new Summary("mind.trendlyne.intelligence.v1",true,now,List.copyOf(coverage),List.copyOf(rows),List.copyOf(cat),List.copyOf(comparisons),
            !permitted?"SOURCE_USE_UNVERIFIED":comparisons.isEmpty()?"AWAITING_COMPLETED_FORWARD_SESSIONS":"OBSERVATIONAL_COMPARISON_NOT_CAUSAL");
    }
}
