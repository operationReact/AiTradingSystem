package in.aitradingsystem.backtest;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.*;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** One background CPU worker, fixed most-recent 80 expected sessions, strict 60/20 split.
 * Results are private, preliminary and revision-bound, never execution permission. */
@Service
public class MindHistoryPreliminaryReplay {
    private final JdbcTemplate jdbc;
    private final InstrumentMasterService instruments;
    private final UpstoxNseEquityIsinSource identities;
    private final MarketSessionCalendar calendar;
    private final IntradayResearchBatchBacktestService replay;
    private final MindHistoryIngestionService ingestion;
    private final ObjectMapper mapper;
    private final String owner,revision;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean();
    public MindHistoryPreliminaryReplay(JdbcTemplate jdbc,InstrumentMasterService instruments,
            UpstoxNseEquityIsinSource identities,MarketSessionCalendar calendar,IntradayResearchBatchBacktestService replay,
            MindHistoryIngestionService ingestion,ObjectMapper mapper,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner,
            @Value("${APP_BUILD_REVISION:UNKNOWN}") String revision){
        this.jdbc=jdbc;this.instruments=instruments;this.identities=identities;this.calendar=calendar;this.replay=replay;
        this.ingestion=ingestion;this.mapper=mapper;this.owner=owner;this.revision=revision;
    }
    record Candidate(UUID run,long instrument,String symbol,String isin,UUID catalogue,LocalDate through){}
    @Scheduled(initialDelay=30000,fixedDelay=10000)
    public void tick(){
        if(!ingestion.authorizes(owner)||!revision.matches("[a-f0-9]{40}")||!busy.compareAndSet(false,true))return;
        worker.submit(()->{try{runOne();}finally{busy.set(false);}});
    }
    private void runOne(){
        var candidates=jdbc.query("""
            SELECT q.run_id,q.instrument_id,q.symbol,q.isin,q.catalogue_version,r.date_through
            FROM mind_history_ingestion_replay q JOIN mind_history_ingestion_run r ON r.id=q.run_id
            WHERE r.owner_subject=? AND (q.state='WAITING_DATA' OR (q.state='RUNNING' AND q.updated_at<now()-interval '2 hours'))
            ORDER BY r.created_at DESC,q.instrument_id LIMIT 100
            """,(rs,n)->new Candidate(rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getString(4),
                rs.getObject(5,UUID.class),rs.getObject(6,LocalDate.class)),owner);
        for(var c:candidates){
            // A single fixed, comparable, pre-CAS preliminary cohort for the initial run.
            // Never represent this result as the latest-period replay. Persist the actual dates.
            var cutoff=c.through().equals(LocalDate.of(2026,11,30))?LocalDate.of(2026,7,31):c.through();
            var dates=MindHistoryIngestionService.regularSessionDates(calendar,cutoff.minusMonths(6),cutoff);
            if(dates.size()<80)continue;
            dates=List.copyOf(dates.subList(dates.size()-80,dates.size()));
            LocalDate from=dates.getFirst(),through=dates.getLast();
            var expected=new HashMap<LocalDate,Integer>();
            boolean reliance="RELIANCE-EQ".equals(c.symbol());
            for(var day:dates)expected.put(day,reliance?RelianceContinuousSession.fiveMinuteBars(day):75);
            var counts=new HashMap<LocalDate,Integer>();
            jdbc.query("""
                SELECT v.session_date,count(*)::integer FROM owner_private_upstox_intraday_candle v
                JOIN owner_private_upstox_intraday_attempt a ON a.owner_subject=v.owner_subject AND a.isin=v.isin AND a.session_date=v.session_date
                WHERE v.owner_subject=? AND v.isin=? AND v.trading_symbol=? AND v.session_date BETWEEN ? AND ? AND a.status='SUCCEEDED'
                GROUP BY v.session_date
                """,(rs,n)->{counts.put(rs.getObject(1,LocalDate.class),rs.getInt(2));return 0;},owner,c.isin(),c.symbol(),from,through);
            if(!expected.equals(counts))continue;
            int claimed=jdbc.update("""
                UPDATE mind_history_ingestion_replay SET state='RUNNING',date_from=?,date_through=?,evaluator_revision=?,updated_at=now()
                WHERE run_id=? AND instrument_id=? AND (state='WAITING_DATA' OR (state='RUNNING' AND updated_at<now()-interval '2 hours'))
                """,from,through,revision,c.run(),c.instrument());
            if(claimed!=1)continue;
            ingestion.replayUpdated();
            try{
                var instrument=instruments.requireActiveInstrument(c.instrument());
                if(!c.catalogue().equals(instrument.catalogueVersion())||!c.symbol().equals(instrument.tradingSymbol())
                        ||!identities.resolve("NSE",c.symbol()).filter(c.isin()::equals).isPresent())throw new IllegalStateException("IDENTITY_CHANGED");
                var rows=jdbc.query("""
                    SELECT candle_time,open_price,high_price,low_price,close_price,volume,source,fetched_at
                    FROM owner_private_upstox_intraday_candle
                    WHERE owner_subject=? AND isin=? AND trading_symbol=? AND session_date BETWEEN ? AND ?
                    ORDER BY candle_time LIMIT 6001
                    """,(rs,n)->new MarketCandle(0,instrument.id(),"NSE",instrument.tradingSymbol(),
                        instrument.symbolToken(),instrument.catalogueVersion(),"FIVE_MINUTE",rs.getTimestamp(1).toInstant(),
                        rs.getBigDecimal(2),rs.getBigDecimal(3),rs.getBigDecimal(4),rs.getBigDecimal(5),rs.getLong(6),
                        rs.getString(7),rs.getTimestamp(8).toInstant()),owner,c.isin(),c.symbol(),from,through);
                var request=new IntradayResearchBatchBacktestService.Request(instrument.id(),from,through,60,BigDecimal.valueOf(5),BigDecimal.valueOf(5));
                var result=IntradayResearchBatchBacktestService.attachPreliminaryShortlist(replay.evaluateSnapshot(request,instrument,dates,rows,"UPSTOX_OWNER_PRIVATE"));
                if(result.status()!=IntradayResearchBatchBacktestService.Status.COMPLETE_UNCERTIFIED
                        ||!instrument.equals(instruments.requireActiveInstrument(c.instrument())))throw new IllegalStateException("REPLAY_REJECTED");
                int strategies=(int)result.evaluations().stream().map(e->e.strategyId()).distinct().count();
                jdbc.update("""
                    UPDATE mind_history_ingestion_replay SET state='COMPLETE_UNCERTIFIED',evaluation_count=?,strategy_count=?,
                        result_json=CAST(? AS jsonb),updated_at=now()
                    WHERE run_id=? AND instrument_id=? AND state='RUNNING'
                    """,result.evaluations().size(),strategies,mapper.writeValueAsString(result),c.run(),c.instrument());
            }catch(Exception failure){
                jdbc.update("UPDATE mind_history_ingestion_replay SET state='FAILED',updated_at=now() WHERE run_id=? AND instrument_id=? AND state='RUNNING'",c.run(),c.instrument());
            }
            ingestion.replayUpdated();return;
        }
    }
    @PreDestroy public void close(){worker.shutdownNow();}
}
