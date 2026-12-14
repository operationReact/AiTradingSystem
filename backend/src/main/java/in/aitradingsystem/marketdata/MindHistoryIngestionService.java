package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import in.aitradingsystem.scanner.MindLiveCurrentRoster;
import jakarta.annotation.PreDestroy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Durable monthly acquisition, confined to the configured owner's private research archive.
 * No live trading, shared data publication, or certificate creation. */
@Service
public class MindHistoryIngestionService {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    static final int TARGET=100, MONTHS=24, WORKERS=8, REQUESTS_PER_MINUTE=50;
    // Explicit priority list, intersected with verified current MIS and ISIN identity.
    // This is a research cohort, not a claim of historical index membership.
    private static final String PRIORITY="RELIANCE TCS HDFCBANK ICICIBANK INFY SBIN BHARTIARTL LT ITC AXISBANK KOTAKBANK HINDUNILVR BAJFINANCE MARUTI M&M SUNPHARMA TITAN ULTRACEMCO NTPC POWERGRID ONGC TATASTEEL JSWSTEEL HCLTECH WIPRO TECHM ADANIENT ADANIPORTS ASIANPAINT NESTLEIND BAJAJFINSV COALINDIA GRASIM EICHERMOT DRREDDY CIPLA DIVISLAB APOLLOHOSP BRITANNIA HEROMOTOCO BPCL HINDALCO TATACONSUM TRENT BEL SHRIRAMFIN INDUSINDBK UPL SBILIFE HDFCLIFE JIOFIN BAJAJ-AUTO TVSMOTOR DLF ZOMATO ETERNAL HAL IRCTC IRFC RVNL PFC RECLTD IOC GAIL PIDILITIND DABUR GODREJCP MARICO COLPAL BERGEPAINT AMBUJACEM ACC SHREECEM ABB SIEMENS BOSCHLTD CUMMINSIND BANKBARODA PNB CANBK UNIONBANK IDFCFIRSTB FEDERALBNK INDHOTEL MOTHERSON AUROPHARMA LUPIN TORNTPHARM ALKEM BIOCON MAXHEALTH FORTIS ICICIPRULI ICICIGI SBICARD HDFCAMC MUTHOOTFIN CHOLAFIN MANAPPURAM DMART NYKAA PAYTM POLICYBZR NAUKRI PERSISTENT COFORGE MPHASIS LTIM OFSS DIXON VOLTAS HAVELLS POLYCAB KEI ASTRAL SRF PIIND DEEPAKNTR GNFC BHEL NHPC SJVN SUZLON IEX CROMPTON TATAPOWER MANKIND";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final InstrumentMasterService instruments;
    private final UpstoxAnalyticsSource source;
    private final UpstoxNseEquityIsinSource identities;
    private final MindLiveCurrentRoster roster;
    private final MarketSessionCalendar calendar;
    private final OwnerPrivateUpstoxIntradayArchive archive;
    private final Clock clock;
    private final String owner;
    private final boolean enabled;
    private final ExecutorService workers=Executors.newFixedThreadPool(WORKERS);
    private final ExecutorService coordinator=Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<SseEmitter> clients=new CopyOnWriteArrayList<>();
    private final java.util.concurrent.atomic.AtomicBoolean eventPending=new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService events=Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger active=new java.util.concurrent.atomic.AtomicInteger();
    private volatile UUID run;
    private volatile String startup="IDLE";
    private long nextRequestNanos;
    private long pauseUntilNanos;

    public MindHistoryIngestionService(JdbcTemplate jdbc,TransactionTemplate tx,InstrumentMasterService instruments,
            UpstoxAnalyticsSource source,UpstoxNseEquityIsinSource identities,MindLiveCurrentRoster roster,
            MarketSessionCalendar calendar,OwnerPrivateUpstoxIntradayArchive archive,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner,
            @Value("${MINTTICK_MIND_INGESTION_ENABLED:false}") boolean enabled) {
        this.jdbc=jdbc;this.tx=tx;this.instruments=instruments;this.source=source;this.identities=identities;
        this.roster=roster;this.calendar=calendar;this.archive=archive;this.clock=clock;this.owner=owner;this.enabled=enabled;
    }
    public boolean authorizes(String subject){return owner!=null&&!owner.isBlank()&&owner.equals(subject);}
    record Stock(long id,String symbol,String isin,UUID catalogue){}
    record Window(long id,String symbol,String isin,UUID catalogue,LocalDate from,LocalDate through,int attempts){}
    public record StockFlow(String symbol,int windows,int completed,int incomplete,long candles,String stage,Instant updatedAt){}
    public record Snapshot(String state,Instant asOf,int target,int months,int workerLimit,int workersActive,
            long totalWindows,long completedWindows,long failedWindows,long requests,long requestsLastMinute,
            long storedCandles,long expectedSessions,long storedSessions,List<StockFlow> stocks,String backtestState,long backtestWaiting,long backtestRunning,long backtestCompleted,long backtestFailed,
            MindResearchTelemetry.Snapshot extendedResearch){
        public Snapshot(String state,Instant asOf,int target,int months,int workerLimit,int workersActive,
                long totalWindows,long completedWindows,long failedWindows,long requests,long requestsLastMinute,
                long storedCandles,long expectedSessions,long storedSessions,List<StockFlow> stocks,String backtestState,
                long backtestWaiting,long backtestRunning,long backtestCompleted,long backtestFailed){
            this(state,asOf,target,months,workerLimit,workersActive,totalWindows,completedWindows,failedWindows,
                requests,requestsLastMinute,storedCandles,expectedSessions,storedSessions,stocks,backtestState,
                backtestWaiting,backtestRunning,backtestCompleted,backtestFailed,null);
        }
    }

    /** Starts only on explicit enabled configuration or authenticated owner command. */
    @Scheduled(initialDelay=15000,fixedDelay=15000)
    public void resumeConfigured(){if(enabled&&"IDLE".equals(startup)&&authorizes(owner)&&source.enabled())start();}
    public synchronized void start(){
        if(!authorizes(owner)||!source.enabled())throw new IllegalStateException("OWNER_OR_SOURCE_UNAVAILABLE");
        if(run!=null||"INITIALIZING".equals(startup))return;
        startup="INITIALIZING";
        coordinator.submit(()->{
            try{
                var dates=windows(LocalDate.now(clock.withZone(INDIA)));
                var start=dates.getLast();var end=dates.getFirst().plusMonths(1).minusDays(1);
                UUID id=jdbc.query("SELECT id FROM mind_history_ingestion_run WHERE owner_subject=? AND date_from=? AND date_through=?",
                        (rs,n)->rs.getObject(1,UUID.class),owner,start,end).stream().findFirst().orElse(null);
                if(id==null){
                    var snapshot=roster.snapshot();
                    var bySymbol=new HashMap<String,Map.Entry<String,in.aitradingsystem.scanner.MindLiveBarAggregator.Listing>>();
                    snapshot.listings().entrySet().forEach(e->bySymbol.put(e.getValue().symbol(),e));
                    var selected=new ArrayList<Stock>();
                    var seen=new HashSet<Long>();
                    for(String symbol:PRIORITY.split(" ")){
                        var item=bySymbol.get(symbol+"-EQ");
                        if(item==null||!seen.add(item.getValue().instrumentId()))continue;
                        String isin=item.getKey().substring("NSE_EQ|".length());
                        if(!identities.resolve("NSE",item.getValue().symbol()).filter(isin::equals).isPresent())continue;
                        selected.add(new Stock(item.getValue().instrumentId(),item.getValue().symbol(),isin,item.getValue().catalogueVersion()));
                        if(selected.size()==TARGET)break;
                    }
                    if(selected.size()!=TARGET)throw new IllegalStateException("VERIFIED_COHORT_INCOMPLETE");
                    final UUID fresh=UUID.randomUUID();
                    tx.executeWithoutResult(t->{
                        jdbc.update("INSERT INTO mind_history_ingestion_run(id,owner_subject,date_from,date_through,roster_digest,status) VALUES (?,?,?,?,?,'RUNNING')",
                                fresh,owner,start,end,snapshot.sourceSha256());
                        var rows=new ArrayList<Object[]>();
                        for(var date:dates)for(var stock:selected)rows.add(new Object[]{fresh,stock.id(),stock.symbol(),stock.isin(),stock.catalogue(),date,date.plusMonths(1).minusDays(1)});
                        jdbc.batchUpdate("""
                            INSERT INTO mind_history_ingestion_window(run_id,instrument_id,symbol,isin,catalogue_version,date_from,date_through,state)
                            VALUES (?,?,?,?,?,?,?,'QUEUED')
                            """,rows);
                        jdbc.batchUpdate("""
                            INSERT INTO mind_history_ingestion_replay(run_id,instrument_id,symbol,isin,catalogue_version,state)
                            VALUES (?,?,?,?,?,'WAITING_DATA')
                            """,selected.stream().map(stock->new Object[]{fresh,stock.id(),stock.symbol(),stock.isin(),stock.catalogue()}).toList());
                    });
                    id=fresh;
                }
                run=id;
                // One production service instance owns this run. Restart only abandoned in-flight windows.
                jdbc.update("UPDATE mind_history_ingestion_window SET state='RETRY',available_at=now(),updated_at=now() WHERE run_id=? AND state IN ('DOWNLOADING','VALIDATING','STORING')",id);
                jdbc.update("""
                    UPDATE mind_history_ingestion_window w SET state='RETRY',available_at=now(),attempts=0,updated_at=now()
                    WHERE w.run_id=? AND w.state IN ('INCOMPLETE','FAILED') AND EXISTS (
                      SELECT 1 FROM mind_history_cas_attestation a WHERE a.isin=w.isin
                      AND a.session_date BETWEEN w.date_from AND w.date_through AND a.verified_at>w.updated_at)
                    """,id);
                jdbc.update("UPDATE mind_history_ingestion_run SET status='RUNNING' WHERE id=? AND EXISTS (SELECT 1 FROM mind_history_ingestion_window WHERE run_id=? AND state IN ('QUEUED','RETRY'))",id,id);
                startup="RUNNING";
                for(int i=0;i<WORKERS;i++)workers.submit(this::work);
                publish();
            }catch(RuntimeException failure){startup="INITIALIZATION_FAILED";publish();}
        });
    }
    static List<LocalDate> windows(LocalDate today){
        var result=new ArrayList<LocalDate>();
        var first=today.withDayOfMonth(1);
        for(int i=1;i<=MONTHS;i++)result.add(first.minusMonths(i));
        return List.copyOf(result);
    }
    /** Full regular continuous sessions only; special Muhurat sessions are not missing 75-bar days. */
    public static List<LocalDate> regularSessionDates(MarketSessionCalendar calendar,LocalDate from,LocalDate through){
        return calendar.expectedSessionDates(from,through,INTERVAL).stream()
            .filter(day->!day.equals(LocalDate.of(2025,10,21)))
            .filter(day->{
                var slots=calendar.expectedSlots(day,INTERVAL);
                return slots.size()==75 && slots.getFirst().timestamp().equals(day.atTime(9,15).atZone(INDIA).toInstant());
            }).toList();
    }
    private Window claim(){
        return jdbc.query("""
            WITH picked AS (
              SELECT run_id,instrument_id,date_from FROM mind_history_ingestion_window
              WHERE run_id=? AND state IN ('QUEUED','RETRY') AND available_at<=now()
              ORDER BY date_from DESC,instrument_id LIMIT 1 FOR UPDATE SKIP LOCKED)
            UPDATE mind_history_ingestion_window w SET state='DOWNLOADING',attempts=w.attempts+1,updated_at=now()
            FROM picked p WHERE w.run_id=p.run_id AND w.instrument_id=p.instrument_id AND w.date_from=p.date_from
            RETURNING w.instrument_id,w.symbol,w.isin,w.catalogue_version,w.date_from,w.date_through,w.attempts
            """,(rs,n)->new Window(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getObject(4,UUID.class),
                rs.getObject(5,LocalDate.class),rs.getObject(6,LocalDate.class),rs.getInt(7)),run).stream().findFirst().orElse(null);
    }
    private void work(){
        active.incrementAndGet();
        try{
            while(!Thread.currentThread().isInterrupted()){
                if(!storageAvailable()){
                    startup="PAUSED";
                    jdbc.update("UPDATE mind_history_ingestion_run SET status='PAUSED' WHERE id=?",run);
                    publish();Thread.sleep(30000);continue;
                }
                if("PAUSED".equals(startup)){
                    startup="RUNNING";
                    jdbc.update("UPDATE mind_history_ingestion_run SET status='RUNNING' WHERE id=?",run);
                }
                var w=claim();
                if(w==null){
                    Long pending=jdbc.queryForObject("SELECT count(*) FROM mind_history_ingestion_window WHERE run_id=? AND state IN ('QUEUED','RETRY','DOWNLOADING','VALIDATING','STORING')",Long.class,run);
                    if(pending==null||pending==0)break;
                    Thread.sleep(2000);continue;
                }
                publish();
                try{process(w);}
                catch(RuntimeException e){
                    boolean limited="UPSTOX_RATE_LIMITED".equals(e.getMessage());
                    if(limited)pauseFor(1800);
                    String reason=limited?"RATE_LIMITED":"SOURCE_OR_STORAGE_FAILURE";
                    jdbc.update("""
                        UPDATE mind_history_ingestion_window SET state=?,reason=?,available_at=now()+ (? * interval '1 second'),updated_at=now()
                        WHERE run_id=? AND instrument_id=? AND date_from=?
                        """,w.attempts()<3?"RETRY":"FAILED",reason,limited?1800:60,run,w.id(),w.from());
                }
                publish();
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        finally{
            if(active.decrementAndGet()==0){
                Long pending=jdbc.queryForObject("SELECT count(*) FROM mind_history_ingestion_window WHERE run_id=? AND state<>'STORED'",Long.class,run);
                startup=pending!=null&&pending==0?"COMPLETE":"PARTIAL";
                jdbc.update("UPDATE mind_history_ingestion_run SET status=? WHERE id=?",startup,run);publish();
            }
        }
    }
    static boolean storageAvailable(){
        try{
            return java.nio.file.Files.getFileStore(java.nio.file.Path.of("/")).getUsableSpace()>=3L*1024*1024*1024;
        }catch(java.io.IOException e){return false;}
    }
    private synchronized void pauseFor(int seconds){pauseUntilNanos=Math.max(pauseUntilNanos,System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds));}
    // Every request reserves one durable slot before contacting the broker; a restart
    // cannot reset the rolling 30-minute quota. Reserve headroom for existing readers.
    private synchronized void permit() throws InterruptedException{
        for(;;){
            long now=System.nanoTime();
            long remaining=Math.max(nextRequestNanos,pauseUntilNanos)-now;
            if(remaining>0){TimeUnit.NANOSECONDS.timedWait(this,Math.min(remaining,TimeUnit.SECONDS.toNanos(2)));continue;}
            Long count=jdbc.queryForObject("SELECT count(*) FROM mind_history_ingestion_request WHERE requested_at>now()-interval '30 minutes'",Long.class);
            if(count!=null&&count>=1500){wait(1000);continue;}
            jdbc.update("INSERT INTO mind_history_ingestion_request(run_id) VALUES (?)",run);
            nextRequestNanos=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1200);
            notifyAll();return;
        }
    }
    private void stage(Window w,String state){
        jdbc.update("UPDATE mind_history_ingestion_window SET state=?,updated_at=now() WHERE run_id=? AND instrument_id=? AND date_from=?",state,run,w.id(),w.from());publish();
    }
    private void process(Window w) throws InterruptedException {
        var instrument=instruments.requireActiveInstrument(w.id());
        if(!w.catalogue().equals(instrument.catalogueVersion())||!w.symbol().equals(instrument.tradingSymbol())
                ||!identities.resolve("NSE",w.symbol()).filter(w.isin()::equals).isPresent())throw new IllegalStateException("IDENTITY_CHANGED");
        var dates=regularSessionDates(calendar,w.from(),w.through());
        var existing=existingSessions(w);
        var auctionDates=new HashSet<>(jdbc.query("SELECT session_date FROM mind_history_cas_attestation WHERE isin=? AND session_date BETWEEN ? AND ?",(rs,n)->rs.getObject(1,LocalDate.class),w.isin(),w.from(),w.through()));
        boolean needs=dates.stream().anyMatch(d->!existing.containsKey(d));
        Map<LocalDate,List<UpstoxAnalyticsSource.Candle>> grouped=new HashMap<>();
        if(needs){
            permit();
            var response=source.historicalEquityMonthlyBatch("NSE_EQ|"+w.isin(),w.from(),w.through());
            // Do not accept any session from a response with malformed provider rows.
            if(response.rejectedRows()!=0)throw new IllegalStateException("INVALID_PROVIDER_ROWS");
            for(var row:response.candles()){
                var day=row.time().atZone(INDIA).toLocalDate();
                if(day.isBefore(w.from())||day.isAfter(w.through()))throw new IllegalStateException("OUT_OF_RANGE");
                grouped.computeIfAbsent(day,d->new ArrayList<>()).add(row);
            }
        }
        stage(w,"VALIDATING");
        int complete=0,candles=0;
        var fetched=clock.instant();
        for(var day:dates){
            // Reliance has separately attested shorter continuous sessions.
            // Do not extrapolate that exchange rule to other equities.
            boolean auction="RELIANCE-EQ".equals(w.symbol())||auctionDates.contains(day);
            var slots=auction?RelianceContinuousSession.expectedSlots(calendar,day):calendar.expectedSlots(day,INTERVAL);
            int expected=auction?RelianceContinuousSession.fiveMinuteBars(day):75;
            if(slots.size()!=expected)continue;
            if(existing.getOrDefault(day,0)==expected){complete++;candles+=expected;continue;}
            var rows=grouped.getOrDefault(day,List.of()).stream()
                    .filter(c->!auction||!RelianceContinuousSession.isAuctionTime(day,c.time().atZone(INDIA).toLocalTime()))
                    .sorted(Comparator.comparing(UpstoxAnalyticsSource.Candle::time)).toList();
            List<MarketCandle> valid;
            try{valid=SharedFiveMinuteSessionValidator.prepareExactSession(instrument,day,slots,rows,fetched,expected);}
            catch(MarketDataException invalid){
                String reason=rows.isEmpty()?"NO_PROVIDER_ROWS":rows.size()!=expected?"ROW_COUNT_MISMATCH":"INVALID_OR_MISALIGNED_CANDLE";
                if(!auction&&RelianceContinuousSession.fiveMinuteBars(day)==72&&rows.size()!=75)
                    reason="CAS_ELIGIBILITY_UNVERIFIED";
                jdbc.update("""
                    INSERT INTO mind_history_ingestion_gap(run_id,instrument_id,session_date,expected_bars,observed_bars,reason)
                    VALUES (?,?,?,?,?,?) ON CONFLICT(run_id,instrument_id,session_date) DO UPDATE SET
                    expected_bars=excluded.expected_bars,observed_bars=excluded.observed_bars,reason=excluded.reason,updated_at=now()
                    """,run,w.id(),day,expected,rows.size(),reason);
                continue;
            }
            if(!instrument.equals(instruments.requireActiveInstrument(w.id()))
                    ||!identities.resolve("NSE",w.symbol()).filter(w.isin()::equals).isPresent())throw new IllegalStateException("IDENTITY_CHANGED");
            stage(w,"STORING");
            var attempt=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            if(!archive.claim(owner,w.isin(),day,attempt))continue;
            try{
                tx.executeWithoutResult(t->{
                    int changed=jdbc.update("""
                        UPDATE owner_private_upstox_intraday_attempt SET status='SUCCEEDED',source_interval_minutes=5
                        WHERE owner_subject=? AND isin=? AND session_date=? AND attempted_at=? AND status='RUNNING'
                        """,owner,w.isin(),day,attempt.atOffset(ZoneOffset.UTC));
                    if(changed!=1)throw new IllegalStateException("CLAIM_CHANGED");
                    var batch=valid.stream().map(c->new Object[]{owner,w.isin(),w.symbol(),day,c.candleTime().atOffset(ZoneOffset.UTC),
                            c.open(),c.high(),c.low(),c.close(),c.volume(),fetched.atOffset(ZoneOffset.UTC)}).toList();
                    jdbc.batchUpdate("""
                        INSERT INTO owner_private_upstox_intraday_candle(owner_subject,isin,trading_symbol,session_date,candle_time,
                            open_price,high_price,low_price,close_price,volume,source,fetched_at)
                        VALUES (?,?,?,?,?,?,?,?,?,?,'UPSTOX_OWNER_PRIVATE',?)
                        """,batch);
                });
                complete++;candles+=expected;
                jdbc.update("""
                    UPDATE mind_history_ingestion_window SET stored_sessions=?,stored_candles=?,expected_sessions=?,updated_at=now()
                    WHERE run_id=? AND instrument_id=? AND date_from=?
                    """,complete,candles,dates.size(),run,w.id(),w.from());publish();
            }catch(RuntimeException failure){archive.fail(owner,w.isin(),day,attempt);throw failure;}
        }
        // Recount committed sessions, including sessions a legacy worker finished concurrently.
        var stored=existingSessions(w);complete=0;candles=0;
        for(var day:dates){int count=stored.getOrDefault(day,0);int expected=("RELIANCE-EQ".equals(w.symbol())||auctionDates.contains(day))?RelianceContinuousSession.fiveMinuteBars(day):75;
            if(count==expected){complete++;candles+=count;jdbc.update("DELETE FROM mind_history_ingestion_gap WHERE run_id=? AND instrument_id=? AND session_date=?",run,w.id(),day);}}
        jdbc.update("""
            UPDATE mind_history_ingestion_window SET state=?,expected_sessions=?,stored_sessions=?,stored_candles=?,reason=?,updated_at=now()
            WHERE run_id=? AND instrument_id=? AND date_from=?
            """,complete==dates.size()?"STORED":"INCOMPLETE",dates.size(),complete,candles,
                complete==dates.size()?null:"SESSION_QUALITY_OR_COVERAGE",run,w.id(),w.from());
    }
    private Map<LocalDate,Integer> existingSessions(Window w){
        var result=new HashMap<LocalDate,Integer>();
        jdbc.query("""
            SELECT c.session_date,count(*)::integer FROM owner_private_upstox_intraday_candle c
            JOIN owner_private_upstox_intraday_attempt a ON a.owner_subject=c.owner_subject AND a.isin=c.isin AND a.session_date=c.session_date
            WHERE c.owner_subject=? AND c.isin=? AND c.trading_symbol=? AND c.session_date BETWEEN ? AND ? AND a.status='SUCCEEDED'
            GROUP BY c.session_date
            """,(rs,n)->{result.put(rs.getObject(1,LocalDate.class),rs.getInt(2));return 0;},owner,w.isin(),w.symbol(),w.from(),w.through());
        return result;
    }
    public Snapshot snapshot(){
        UUID id=run;
        if(id==null)return new Snapshot(startup,clock.instant(),TARGET,MONTHS,WORKERS,0,0,0,0,0,0,0,0,0,List.of(),"NOT_STARTED",0,0,0,0);
        var stocks=jdbc.query("""
            SELECT symbol,count(*)::integer,count(*) FILTER(WHERE state='STORED')::integer,
                count(*) FILTER(WHERE state IN ('INCOMPLETE','FAILED'))::integer,coalesce(sum(stored_candles),0),
                CASE WHEN bool_or(state='STORING') THEN 'STORING' WHEN bool_or(state='VALIDATING') THEN 'VALIDATING'
                  WHEN bool_or(state='DOWNLOADING') THEN 'DOWNLOADING' WHEN bool_or(state='RETRY') THEN 'RETRY'
                  WHEN bool_or(state='QUEUED') THEN 'QUEUED' WHEN bool_and(state='STORED') THEN 'STORED' ELSE 'INCOMPLETE' END,
                max(updated_at)
            FROM mind_history_ingestion_window WHERE run_id=? GROUP BY symbol ORDER BY symbol
            """,(rs,n)->new StockFlow(rs.getString(1),rs.getInt(2),rs.getInt(3),rs.getInt(4),rs.getLong(5),rs.getString(6),rs.getTimestamp(7).toInstant()),id);
        var counts=jdbc.queryForMap("""
            SELECT count(*) AS total,count(*) FILTER(WHERE state='STORED') AS completed,
              count(*) FILTER(WHERE state IN ('FAILED','INCOMPLETE')) AS failed,
              coalesce(sum(stored_candles),0) AS candles,coalesce(sum(expected_sessions),0) AS expected,
              coalesce(sum(stored_sessions),0) AS sessions
            FROM mind_history_ingestion_window WHERE run_id=?
            """,id);
        var requests=jdbc.queryForMap("SELECT count(*) AS total,count(*) FILTER(WHERE requested_at>now()-interval '1 minute') AS recent FROM mind_history_ingestion_request WHERE run_id=?",id);
        var replay=jdbc.queryForMap("""
            SELECT count(*) FILTER(WHERE state='WAITING_DATA') AS waiting,
                count(*) FILTER(WHERE state='RUNNING') AS running,
                count(*) FILTER(WHERE state='COMPLETE_UNCERTIFIED') AS complete,
                count(*) FILTER(WHERE state='FAILED') AS failed
            FROM mind_history_ingestion_replay WHERE run_id=?
            """,id);
        return new Snapshot(startup,clock.instant(),TARGET,MONTHS,WORKERS,active.get(),number(counts,"total"),number(counts,"completed"),
                number(counts,"failed"),number(requests,"total"),number(requests,"recent"),number(counts,"candles"),number(counts,"expected"),
                number(counts,"sessions"),stocks,"OWNER_PRIVATE_PRELIMINARY",number(replay,"waiting"),number(replay,"running"),number(replay,"complete"),number(replay,"failed"),MindResearchTelemetry.read(jdbc,owner,id));
    }
    public Optional<String> extendedResearchResult(long instrumentId){
        return MindResearchTelemetry.result(jdbc,owner,run,instrumentId);
    }
    private static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    public synchronized SseEmitter subscribe(){
        if(clients.size()>=2)throw new IllegalStateException("STREAM_LIMIT");
        var emitter=new SseEmitter(120000L);
        clients.add(emitter);emitter.onCompletion(()->clients.remove(emitter));emitter.onTimeout(()->clients.remove(emitter));emitter.onError(e->clients.remove(emitter));
        publish();return emitter;
    }
    /** Replay completion publishes the same live receipt stream. */
    public void replayUpdated(){publish();}
    @Scheduled(fixedDelay=10000)
    public void heartbeat(){publish();}
    private void publish(){
        if(clients.isEmpty()||!eventPending.compareAndSet(false,true))return;
        events.submit(()->{
            try{
                var data=snapshot();
                for(var emitter:clients)try{emitter.send(SseEmitter.event().name("snapshot").data(data));}
                catch(Exception gone){clients.remove(emitter);emitter.complete();}
            }finally{eventPending.set(false);}
        });
    }
    @PreDestroy public void close(){workers.shutdownNow();coordinator.shutdownNow();events.shutdownNow();clients.forEach(SseEmitter::complete);}
}
