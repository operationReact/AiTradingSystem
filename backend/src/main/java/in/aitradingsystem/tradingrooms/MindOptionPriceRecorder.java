package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.config.SchedulingConfig;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxFnoInstrumentUniverse.Contract;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService.DisplayQuote;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Saves one real price a minute for each Nifty and Bank Nifty option already on the live feed, so
 * strategies can be replayed on quotes instead of modelled premiums. It reads the in-memory feed only:
 * no provider call, subscription, signal or order. Upstox permits storage for the account holder's
 * private use, so nothing here may be served to another user or a customer API.
 */
@Service
public class MindOptionPriceRecorder {
    static final Set<String> UNDERLYINGS=Set.of("NSE_INDEX|Nifty 50","NSE_INDEX|Nifty Bank");
    static final Duration KEEP=Duration.ofDays(120);
    private static final Logger LOG=LoggerFactory.getLogger(MindOptionPriceRecorder.class);
    private final JdbcTemplate jdbc;
    private final ObjectProvider<UpstoxFnoV3LiveFeedService> feed;
    private final FnoFuturesContractRegistry master;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean enabled;
    private final Map<Contract,Integer> ids=new HashMap<>();
    /** Tradable price range per instrument since the last minute's save. */
    private final Map<String,Range> ranges=new HashMap<>();
    private int savedToday;
    private int minutesToday;

    public MindOptionPriceRecorder(JdbcTemplate jdbc,ObjectProvider<UpstoxFnoV3LiveFeedService> feed,
            FnoFuturesContractRegistry master,MarketSessionCalendar calendar,Clock clock,
            @Value("${app.mind.option-price-recorder.enabled:false}") boolean enabled){
        this.jdbc=jdbc;this.feed=feed;this.master=master;this.calendar=calendar;this.clock=clock;this.enabled=enabled;
    }

    record Range(int bidLow,int bidHigh,int askLow,int askHigh){
        Range with(int bid,int ask){return new Range(Math.min(bidLow,bid),Math.max(bidHigh,bid),Math.min(askLow,ask),Math.max(askHigh,ask));}
    }
    private record Row(int contract,DisplayQuote quote,Range range){}

    /** In-memory only. Catches a stop or target touched and reversed between two saved minutes. */
    @Scheduled(fixedDelayString="${app.mind.option-price-recorder.sample-ms:2000}",initialDelayString="30000",
        scheduler=SchedulingConfig.OPTION_RECORD)
    public synchronized void sample(){
        if(!enabled)return;
        if(!calendar.isInsideFnoSession(clock.instant())){ranges.clear();return;}
        var stream=feed.getIfAvailable();
        if(stream!=null)for(var q:stream.eligibleDisplaySnapshot())observe(q);
    }
    private void observe(DisplayQuote q){
        if(!book(q))return;
        int bid=paise(q.bid()),ask=paise(q.ask());
        ranges.merge(q.instrumentKey(),new Range(bid,bid,ask,ask),(old,one)->old.with(bid,ask));
    }
    private static boolean book(DisplayQuote q){
        return q.bid()!=null&&q.ask()!=null&&q.bid().signum()>0&&q.bid().compareTo(q.ask())<=0;
    }

    /** Second 20 avoids the option worker's own top-of-minute analysis writes. */
    @Scheduled(cron="20 * 9-15 * * MON-FRI",zone="Asia/Kolkata",scheduler=SchedulingConfig.OPTION_RECORD)
    public synchronized void record(){
        if(!enabled)return;
        Instant now=clock.instant();
        if(!calendar.isInsideFnoSession(now))return;
        var stream=feed.getIfAvailable();
        if(stream==null)return;
        try{
            var rows=new ArrayList<Row>();
            for(var q:stream.eligibleDisplaySnapshot()){
                var c=master.listedInstrument(q.instrumentKey()).orElse(null);
                if(c==null||!UNDERLYINGS.contains(c.underlyingKey())||!Set.of("CE","PE").contains(c.type())||c.strikePrice()==null)continue;
                observe(q);
                rows.add(new Row(ids.computeIfAbsent(c,this::contractId),q,ranges.get(q.instrumentKey())));
            }
            if(rows.isEmpty())return;
            save(Timestamp.from(now.truncatedTo(ChronoUnit.MINUTES)),rows);
            savedToday+=rows.size();minutesToday++;
        }catch(RuntimeException failure){
            // A missed minute stays missing; it is never filled with an estimate.
            LOG.warn("Option price minute not saved: {}",failure.getClass().getSimpleName());
        }finally{ranges.clear();}
    }

    @Scheduled(cron="0 20 16 * * *",zone="Asia/Kolkata",scheduler=SchedulingConfig.OPTION_RECORD)
    public synchronized void finishDay(){
        if(!enabled)return;
        int removed=jdbc.update("DELETE FROM mind_option_price_minute WHERE minute_at<?",Timestamp.from(clock.instant().minus(KEEP)));
        LOG.info("Option prices saved today: rows={} minutes={} expiredRowsRemoved={}",savedToday,minutesToday,removed);
        savedToday=0;minutesToday=0;ids.clear();
    }

    private Integer contractId(Contract c){
        return jdbc.queryForObject("""
            INSERT INTO mind_option_price_contract(instrument_key,underlying_key,expiry,option_type,strike_paise,lot_size)
            VALUES(?,?,?,?,?,?)
            ON CONFLICT(instrument_key,underlying_key,expiry,option_type,strike_paise,lot_size)
                DO UPDATE SET lot_size=EXCLUDED.lot_size
            RETURNING id
            """,Integer.class,c.instrumentKey(),c.underlyingKey(),c.expiry(),c.type(),paise(c.strikePrice()),c.lotSize());
    }

    private void save(Timestamp minute,ArrayList<Row> rows){
        jdbc.batchUpdate("""
            INSERT INTO mind_option_price_minute(minute_at,contract_id,quoted_at,ltp_paise,bid_paise,ask_paise,
                bid_quantity,ask_quantity,volume,open_interest,iv,delta,
                bid_low_paise,bid_high_paise,ask_low_paise,ask_high_paise)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """,rows,rows.size(),(s,r)->{
                var q=r.quote();
                // A one-sided or crossed book cannot be traded, so only the last price is kept.
                boolean book=book(q);var range=r.range();
                s.setTimestamp(1,minute);s.setInt(2,r.contract());s.setTimestamp(3,Timestamp.from(q.exchangeAt()));
                s.setInt(4,paise(q.ltp()));
                s.setObject(5,book?paise(q.bid()):null,java.sql.Types.INTEGER);
                s.setObject(6,book?paise(q.ask()):null,java.sql.Types.INTEGER);
                s.setObject(7,book?quantity(q.bidQuantity()):null,java.sql.Types.INTEGER);
                s.setObject(8,book?quantity(q.askQuantity()):null,java.sql.Types.INTEGER);
                s.setObject(9,q.volume(),java.sql.Types.BIGINT);s.setObject(10,q.openInterest(),java.sql.Types.BIGINT);
                s.setObject(11,q.iv()==null?null:q.iv().floatValue(),java.sql.Types.REAL);
                s.setObject(12,q.delta()==null?null:q.delta().floatValue(),java.sql.Types.REAL);
                s.setObject(13,range==null?null:range.bidLow(),java.sql.Types.INTEGER);
                s.setObject(14,range==null?null:range.bidHigh(),java.sql.Types.INTEGER);
                s.setObject(15,range==null?null:range.askLow(),java.sql.Types.INTEGER);
                s.setObject(16,range==null?null:range.askHigh(),java.sql.Types.INTEGER);
            });
    }
    private static int paise(BigDecimal rupees){return rupees.movePointRight(2).setScale(0,RoundingMode.HALF_UP).intValueExact();}
    private static Integer quantity(Long value){return value==null||value<0||value>Integer.MAX_VALUE?null:value.intValue();}
}
