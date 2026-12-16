package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** WebSocket-triggered, batched authoritative previous-minute retrieval.
 * One bounded in-flight round; at most three attempts for each prior minute.
 * Only unresolved keys are retried, never synthetic or stale candles.
 */
public final class MindLiveCandleBridge implements AutoCloseable {
    @FunctionalInterface public interface MinuteSource {
        List<MindEquityDataSource.Minute> read(List<String> keys, Instant minute);
    }
    @FunctionalInterface public interface RecoverySource {
        List<MindEquityDataSource.Minute> read(String key,Instant through,Instant observedAt);
    }
    public record Progress(long rounds, long received, long missing, long failures, long busyMinutes,
                           long retryRounds, long recovered,long sessionRecoveryRequests,long sessionRecoveries,
                           MindLatencyHistogram.Snapshot tradeToReceipt,MindLatencyHistogram.Snapshot receiptToMind,
                           MindLatencyHistogram.Snapshot minuteCloseToReceipt) {}
    private final Map<String,Long> roster;
    private final List<String> keys;
    private final MinuteSource source;
    private final int batchLimit;
    private final RecoverySource recoverySource;
    private final java.util.Map<String,Instant> lastRecovery=new java.util.HashMap<>();
    private Instant recoveryMinute,recoveryCooldownUntil;
    private int recoveryRequestsThisMinute;
    private final MindLatencyHistogram tradeToReceipt=new MindLatencyHistogram(),
            receiptToMind=new MindLatencyHistogram(),minuteCloseToReceipt=new MindLatencyHistogram();
    private final AtomicLong sessionRecoveryRequests=new AtomicLong(),sessionRecoveries=new AtomicLong();
    private final MindLiveBarAggregator aggregator;
    private final Clock clock;
    private final MarketSessionCalendar calendar;
    private final BooleanSupplier permitted;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{
        var t=new Thread(r,"mind-authoritative-minutes");t.setDaemon(true);return t;
    });
    private final AtomicLong rounds=new AtomicLong(), received=new AtomicLong(), missing=new AtomicLong(),
            failures=new AtomicLong(), busyMinutes=new AtomicLong(), retryRounds=new AtomicLong(), recovered=new AtomicLong();
    private Instant lastTriggered,lastAttemptAt,lastBusyMinute;
    private Instant calendarMinute;
    private boolean calendarOpen;
    private List<String> remaining=List.of();
    private int attempts;
    private boolean busy;
    private volatile boolean closed;

    public MindLiveCandleBridge(Map<String,Long> roster, MinuteSource source,
            MindLiveBarAggregator aggregator, Clock clock, MarketSessionCalendar calendar,
            BooleanSupplier permitted) {
        this(roster,source,null,aggregator,clock,calendar,permitted,500);
    }
    public MindLiveCandleBridge(Map<String,Long> roster, MinuteSource source,RecoverySource recoverySource,
            MindLiveBarAggregator aggregator, Clock clock, MarketSessionCalendar calendar,
            BooleanSupplier permitted) {
        this(roster,source,recoverySource,aggregator,clock,calendar,permitted,500);
    }
    public MindLiveCandleBridge(Map<String,Long> roster,MinuteSource source,RecoverySource recoverySource,
            MindLiveBarAggregator aggregator,Clock clock,MarketSessionCalendar calendar,
            BooleanSupplier permitted,int batchLimit){
        if(batchLimit<1||batchLimit>500||roster==null||roster.isEmpty()||roster.size()>1500||source==null||aggregator==null
                ||clock==null||calendar==null||permitted==null)throw new IllegalArgumentException("invalid bridge");
        this.roster=Map.copyOf(roster);this.keys=roster.keySet().stream().sorted().toList();
        this.batchLimit=batchLimit;this.source=source;this.recoverySource=recoverySource;this.aggregator=aggregator;this.clock=clock;this.calendar=calendar;this.permitted=permitted;
    }

    public synchronized void onTick(MindEquityDataSource.Tick tick){
        if(closed||tick==null||!roster.containsKey(tick.instrumentKey())
                ||roster.get(tick.instrumentKey())!=tick.instrumentId())return;
        Instant now=clock.instant();
        if(tick.feedAt()==null||tick.feedAt().isAfter(now)||tick.feedAt().isBefore(now.minusSeconds(15)))return;
        // Measure only admitted roster events; cached samples are not exchange tick counts.
        tradeToReceipt.recordBetween(tick.tradedAt(),tick.receivedAt());
        receiptToMind.recordBetween(tick.receivedAt(),now);
        Instant minute=now.truncatedTo(ChronoUnit.MINUTES).minusSeconds(60);
        // Allow the provider a few seconds to publish the previous candle.
        if(now.isBefore(minute.plusSeconds(63)))return;
        if(lastTriggered!=null&&minute.isBefore(lastTriggered))return;
        // The shared calendar can query PostgreSQL. Memoize only this minute's
        // admission decision rather than performing two DB reads for every tick.
        // The collection worker independently rechecks calendar and source rights.
        if(!minute.equals(calendarMinute)){
            boolean open=calendar.isInsideCashSession(now)&&calendar.isInsideCashSession(minute);
            calendarOpen=open;calendarMinute=minute;
        }
        if(!calendarOpen)return;
        if(busy){
            if(!minute.equals(lastTriggered)&&!minute.equals(lastBusyMinute)){
                busyMinutes.incrementAndGet();lastBusyMinute=minute;
            }
            return;
        }
        if(!minute.equals(lastTriggered)){
            lastTriggered=minute;remaining=keys;attempts=0;lastAttemptAt=null;
        }
        if(remaining.isEmpty()||attempts>=3
                ||(lastAttemptAt!=null&&now.isBefore(lastAttemptAt.plusSeconds(5))))return;
        List<String> requested=remaining;
        int attempt=++attempts;
        lastAttemptAt=now;busy=true;
        worker.execute(()->collect(minute,requested,attempt));
    }

    private boolean stillCurrent(Instant minute){
        Instant now=clock.instant();
        return !closed&&calendar.isInsideCashSession(now)
                &&now.truncatedTo(ChronoUnit.MINUTES).minusSeconds(60).equals(minute);
    }

    private void collect(Instant minute,List<String> requested,int attempt){
        var pending=new java.util.LinkedHashSet<>(requested);
        long succeeded=0;
        try{
            if(attempt>1)retryRounds.incrementAndGet();
            if(!stillCurrent(minute)||!permitted.getAsBoolean()){
                failures.incrementAndGet();return;
            }
            rounds.incrementAndGet();
            for(int i=0;i<requested.size();i+=batchLimit){
                var batch=requested.subList(i,Math.min(i+batchLimit,requested.size()));
                try{
                    if(!stillCurrent(minute)||!permitted.getAsBoolean()){
                        failures.incrementAndGet();return;
                    }
                    var data=source.read(batch,minute);
                    if(!stillCurrent(minute)||!permitted.getAsBoolean()){
                        failures.incrementAndGet();return;
                    }
                    Instant now=clock.instant();
                    var unique=new java.util.HashMap<String,MindEquityDataSource.Minute>();
                    var ambiguous=new java.util.HashSet<String>();
                    for(var bar:data){
                        if(bar==null||!batch.contains(bar.key())||!minute.equals(bar.start()))continue;
                        if(unique.putIfAbsent(bar.key(),bar)!=null)ambiguous.add(bar.key());
                    }
                    for(var bar:unique.values()){
                        if(ambiguous.contains(bar.key()))continue;
                        var result=aggregator.accept(new MindLiveBarAggregator.Minute(roster.get(bar.key()),bar.start(),
                                bar.open(),bar.high(),bar.low(),bar.close(),bar.volume(),now));
                        if(result==MindLiveBarAggregator.Result.INVALID||result==MindLiveBarAggregator.Result.GAP
                                ||result==MindLiveBarAggregator.Result.BACKPRESSURE){
                            failures.incrementAndGet();
                        }else{
                            minuteCloseToReceipt.recordBetween(minute.plusSeconds(60),now);
                            pending.remove(bar.key());received.incrementAndGet();succeeded++;
                        }
                    }
                }catch(RuntimeException ex){failures.incrementAndGet();}
            }
            // Normal batched collection takes priority. Recover only symbols with
            // an actual earlier gap; bounded per minute, per key and on provider 429.
            if(recoverySource!=null&&stillCurrent(minute)&&permitted.getAsBoolean()){
                if(!minute.equals(recoveryMinute)){recoveryMinute=minute;recoveryRequestsThisMinute=0;}
                var now=clock.instant();
                if(recoveryCooldownUntil==null||!now.isBefore(recoveryCooldownUntil)){
                    var candidates=pending.stream().filter(k->aggregator.needsRecovery(roster.get(k),minute))
                        .sorted(java.util.Comparator.comparing(k->lastRecovery.getOrDefault(k,Instant.MIN))).toList();
                    for(var key:candidates){
                        now=clock.instant();
                        if(recoveryRequestsThisMinute>=10||!stillCurrent(minute)||!permitted.getAsBoolean())break;
                        var prior=lastRecovery.get(key);
                        if(prior!=null&&now.isBefore(prior.plusSeconds(300)))continue;
                        // Avoid keeping the ordinary quote collector busy until the next minute.
                        if(now.isAfter(minute.plusSeconds(100)))break;
                        lastRecovery.put(key,now);recoveryRequestsThisMinute++;sessionRecoveryRequests.incrementAndGet();
                        try{
                            var data=recoverySource.read(key,minute,now);
                            if(!stillCurrent(minute)||!permitted.getAsBoolean())break;
                            Instant receivedAt=clock.instant();
                            if(data.stream().anyMatch(row->row==null||!key.equals(row.key())))throw new IllegalArgumentException("invalid recovery identity");
                            var prefix=data.stream().map(row->new MindLiveBarAggregator.Minute(roster.get(key),
                                    row.start(),row.open(),row.high(),row.low(),row.close(),row.volume(),receivedAt)).toList();
                            var result=aggregator.recoverPrefix(roster.get(key),minute,prefix,receivedAt);
                            if(result==MindLiveBarAggregator.Result.SUBMITTED||result==MindLiveBarAggregator.Result.BUFFERED
                                    ||result==MindLiveBarAggregator.Result.DUPLICATE){
                                // One sample for the requested minute, not every recovered historical bar.
                                minuteCloseToReceipt.recordBetween(minute.plusSeconds(60),receivedAt);
                                pending.remove(key);received.incrementAndGet();succeeded++;sessionRecoveries.incrementAndGet();
                            }else failures.incrementAndGet();
                        }catch(RuntimeException ex){
                            failures.incrementAndGet();
                            if(ex instanceof MindEquityDataSource.RateLimited){
                                recoveryCooldownUntil=clock.instant().plusSeconds(1800);break;
                            }
                        }
                    }
                }
            }
        }finally{
            synchronized(this){
                // Each missing instrument-minute counts once; successful retries remove it.
                missing.addAndGet(pending.size()-(attempt>1?requested.size():0));
                if(attempt>1)recovered.addAndGet(succeeded);
                remaining=List.copyOf(pending);busy=false;
            }
        }
    }
    public Progress progress(){return new Progress(rounds.get(),received.get(),missing.get(),failures.get(),
            busyMinutes.get(),retryRounds.get(),recovered.get(),sessionRecoveryRequests.get(),sessionRecoveries.get(),
            tradeToReceipt.snapshot(),receiptToMind.snapshot(),minuteCloseToReceipt.snapshot());}
    @Override public synchronized void close(){closed=true;worker.shutdownNow();}
}
