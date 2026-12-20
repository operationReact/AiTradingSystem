package in.aitradingsystem.marketdata;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Read-only, bounded completed-session fallback; never used to authorize orders.
 * Only derived display rows are held in memory, and explicit source rights are checked again on read.
 */
@Component
public class MarketIndexDailyCloseCache {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MarketIndexDailyCloseCache.class);
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final String OWNER_DISPLAY_DOMAIN="historical_index_owner_display";
    private static final int MAX_INDICES=12;
    @org.springframework.beans.factory.annotation.Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}")
    private String ownerSubject="";
    private final MarketOverviewRepository repository;
    private final DailyPreviewSource source;
    private final MarketSessionCalendar calendar;
    private final GoldenSourceRightsRepository rights;
    private final Clock clock;
    private volatile Map<String,MarketOverviewService.IndexRow> rows=Map.of();
    private LocalDate lastPermissionWarning;
    public MarketIndexDailyCloseCache(MarketOverviewRepository repository,DailyPreviewSource source,
            MarketSessionCalendar calendar,GoldenSourceRightsRepository rights,Clock clock){
        this.repository=repository;this.source=source;this.calendar=calendar;this.rights=rights;this.clock=clock;
    }
    private boolean permitted(Instant now){
        return !ownerSubject.isBlank() && rights.isPermitted("ANGEL_ONE",OWNER_DISPLAY_DOMAIN,GoldenSourceRightsRepository.Use.END_USER_DISPLAY,now);
    }
    private List<MarketSession> completed(Instant now){
        var result=new ArrayList<MarketSession>();
        var today=now.atZone(IST).toLocalDate();
        for(int i=0;i<15&&result.size()<2;i++){
            var session=calendar.session(today.minusDays(i));
            if(session!=null&&session.tradingDay()&&!now.isBefore(session.close().toInstant()))result.add(session);
        }
        return result;
    }
    public List<MarketOverviewService.IndexRow> current(){
        var now=clock.instant();
        if(rows.isEmpty()||calendar.isInsideCashSession(now)||!permitted(now))return List.of();
        var sessions=completed(now);
        if(sessions.isEmpty())return List.of();
        var close=sessions.getFirst().close().toInstant();
        return rows.values().stream().filter(r->close.equals(r.exchangeAt())).toList();
    }
    @Scheduled(initialDelayString="30000",fixedDelayString="600000")
    public void refresh(){
        Instant now=clock.instant();
        if(calendar.isInsideCashSession(now))return;
        if(!permitted(now)){
            LocalDate date=now.atZone(IST).toLocalDate();
            if(!date.equals(lastPermissionWarning)){
                LOG.warn("Index daily-close fallback unavailable: owner configuration or historical_index_owner_display evidence unavailable");
                lastPermissionWarning=date;
            }
            return;
        }
        var sessions=completed(now);
        if(sessions.size()!=2)return;
        var recent=sessions.getFirst();var previous=sessions.getLast();
        var updated=new HashMap<String,MarketOverviewService.IndexRow>();
        for(var index:repository.indices().stream().limit(MAX_INDICES).toList()){
            var cached=rows.get(index.indexCode());
            if(cached!=null&&cached.exchangeAt().equals(recent.close().toInstant())){updated.put(index.indexCode(),cached);continue;}
            try{
                var bars=source.dailyCandles(index.exchange(),index.symbolToken(),
                    previous.tradeDate()+" 00:00",recent.tradeDate()+" 23:59");
                build(index,bars,recent,previous).ifPresent(r->updated.put(index.indexCode(),r));
            }catch(RuntimeException unavailable){
                LOG.debug("Index daily-close acquisition unavailable for {} ({})",index.indexCode(),unavailable.getClass().getSimpleName());
            }
        }
        rows=Map.copyOf(updated);
        LOG.info("Owner index daily-close refresh: {} verified rows for {}",rows.size(),recent.tradeDate());
    }
    static Optional<MarketOverviewService.IndexRow> build(MarketOverviewRepository.IndexDefinition index,
            List<HistoricalCandleParser.CandleValues> bars,MarketSession recent,MarketSession previous){
        var byDate=new HashMap<LocalDate,HistoricalCandleParser.CandleValues>();
        for(var bar:bars){
            var date=bar.candleTime().atZone(IST).toLocalDate();
            if(!date.equals(recent.tradeDate())&&!date.equals(previous.tradeDate()))continue;
            if(byDate.putIfAbsent(date,bar)!=null)return Optional.empty();
        }
        var a=byDate.get(recent.tradeDate());var b=byDate.get(previous.tradeDate());
        if(a==null||b==null||a.close().signum()<=0||b.close().signum()<=0)return Optional.empty();
        BigDecimal change=a.close().subtract(b.close()).multiply(BigDecimal.valueOf(100)).divide(b.close(),2,RoundingMode.HALF_UP);
        return Optional.of(new MarketOverviewService.IndexRow(index.indexCode(),index.displayName(),a.close(),b.close(),
            change,a.open(),a.high(),a.low(),a.volume(),recent.close().toInstant(),"LAST_CLOSE","ANGEL_ONE_INDEX_DAILY_CLOSE"));
    }
}
