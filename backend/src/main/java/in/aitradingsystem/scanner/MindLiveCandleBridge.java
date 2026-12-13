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
 * One bounded in-flight round; no periodic universe scan or per-tick REST.
 * Missing minutes remain gaps, never synthetic candles.
 */
public final class MindLiveCandleBridge implements AutoCloseable {
    @FunctionalInterface public interface MinuteSource {
        List<UpstoxAnalyticsSource.EquityMinute> read(List<String> keys, Instant minute);
    }
    public record Progress(long rounds, long received, long missing, long failures, long busyMinutes) {}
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
            failures=new AtomicLong(), busyMinutes=new AtomicLong();
    private Instant lastTriggered;
    private boolean busy,closed;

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
        if(lastTriggered!=null&&!minute.isAfter(lastTriggered))return;
        if(busy){busyMinutes.incrementAndGet();return;}
        lastTriggered=minute;busy=true;worker.execute(()->collect(minute));
    }

    private void collect(Instant minute){
        try{
            if(!permitted.getAsBoolean()) {failures.incrementAndGet();return;}
            rounds.incrementAndGet();
            for(int i=0;i<keys.size();i+=500){
                var batch=keys.subList(i,Math.min(i+500,keys.size()));
                try{
                    if(!permitted.getAsBoolean()) {failures.incrementAndGet();return;}
                    var data=source.read(batch,minute);
                    if(!permitted.getAsBoolean()) {failures.incrementAndGet();return;}
                    Instant now=clock.instant();
                    var seen=new java.util.HashSet<String>();
                    for(var bar:data){
                        if(bar==null||!batch.contains(bar.key())||!minute.equals(bar.start())
                                ||!seen.add(bar.key()))continue;
                        var result=aggregator.accept(new MindLiveBarAggregator.Minute(roster.get(bar.key()),bar.start(),
                                bar.open(),bar.high(),bar.low(),bar.close(),bar.volume(),now));
                        if(result==MindLiveBarAggregator.Result.INVALID||result==MindLiveBarAggregator.Result.GAP
                                ||result==MindLiveBarAggregator.Result.BACKPRESSURE) failures.incrementAndGet();
                        else received.incrementAndGet();
                    }
                    missing.addAndGet(batch.size()-seen.size());
                }catch(RuntimeException ex){failures.incrementAndGet();missing.addAndGet(batch.size());}
            }
        }finally{synchronized(this){busy=false;}}
    }
    public Progress progress(){return new Progress(rounds.get(),received.get(),missing.get(),failures.get(),busyMinutes.get());}
    @Override public synchronized void close(){closed=true;worker.shutdownNow();}
}
