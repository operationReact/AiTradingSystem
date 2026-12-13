package in.aitradingsystem.scanner;

import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxMindEquityLiveFeed;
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
        List<UpstoxAnalyticsSource.EquityMinute> read(List<String> keys, Instant minute);
    }
    public record Progress(long rounds, long received, long missing, long failures, long busyMinutes,
                           long retryRounds, long recovered) {}
    private final Map<String,Long> roster;
    private final List<String> keys;
    private final MinuteSource source;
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
    private List<String> remaining=List.of();
    private int attempts;
    private boolean busy;
    private volatile boolean closed;

    public MindLiveCandleBridge(Map<String,Long> roster, MinuteSource source,
            MindLiveBarAggregator aggregator, Clock clock, MarketSessionCalendar calendar,
            BooleanSupplier permitted) {
        if(roster==null||roster.isEmpty()||roster.size()>1500||source==null||aggregator==null
                ||clock==null||calendar==null||permitted==null)throw new IllegalArgumentException("invalid bridge");
        this.roster=Map.copyOf(roster);this.keys=roster.keySet().stream().sorted().toList();
        this.source=source;this.aggregator=aggregator;this.clock=clock;this.calendar=calendar;this.permitted=permitted;
    }

    public synchronized void onTick(UpstoxMindEquityLiveFeed.Tick tick){
        if(closed||tick==null||!roster.containsKey(tick.instrumentKey())
                ||roster.get(tick.instrumentKey())!=tick.instrumentId())return;
        Instant now=clock.instant();
        if(!calendar.isInsideCashSession(now)||tick.feedAt()==null
                ||tick.feedAt().isAfter(now)||tick.feedAt().isBefore(now.minusSeconds(15)))return;
        Instant minute=now.truncatedTo(ChronoUnit.MINUTES).minusSeconds(60);
        if(!calendar.isInsideCashSession(minute))return;
        // Allow the provider a few seconds to publish the previous candle.
        if(now.isBefore(minute.plusSeconds(63)))return;
        if(lastTriggered!=null&&minute.isBefore(lastTriggered))return;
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
            for(int i=0;i<requested.size();i+=500){
                var batch=requested.subList(i,Math.min(i+500,requested.size()));
                try{
                    if(!stillCurrent(minute)||!permitted.getAsBoolean()){
                        failures.incrementAndGet();return;
                    }
                    var data=source.read(batch,minute);
                    if(!stillCurrent(minute)||!permitted.getAsBoolean()){
                        failures.incrementAndGet();return;
                    }
                    Instant now=clock.instant();
                    var unique=new java.util.HashMap<String,UpstoxAnalyticsSource.EquityMinute>();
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
                            pending.remove(bar.key());received.incrementAndGet();succeeded++;
                        }
                    }
                }catch(RuntimeException ex){failures.incrementAndGet();}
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
            busyMinutes.get(),retryRounds.get(),recovered.get());}
    @Override public synchronized void close(){closed=true;worker.shutdownNow();}
}
