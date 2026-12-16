package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindLiveCandleBridgeTest {
    private static final Instant OPEN=Instant.parse("2026-12-14T03:45:00Z");
    private static final String KEY="NSE_EQ|INE002A01018";
    private static final BigDecimal PRICE=BigDecimal.valueOf(100);
    static final class MutableClock extends Clock {
        final AtomicReference<Instant> now=new AtomicReference<>(OPEN);
        public ZoneId getZone(){return ZoneId.of("UTC");}
        public Clock withZone(ZoneId zone){return this;}
        public Instant instant(){return now.get();}
    }

    @Test void fiveProviderMinutesReachScannerViaTickTriggeredBridge() throws Exception {
        var clock=new MutableClock();
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
        var seen=new CountDownLatch(1);
        var context=new AtomicReference<ScanContext>();
        try(var pipeline=new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,c->{context.set(c);seen.countDown();})){
            var agg=new MindLiveBarAggregator(Map.of(1L,new MindLiveBarAggregator.Listing(1,"RELIANCE-EQ","T1",UUID.randomUUID())),pipeline);
            try(var bridge=new MindLiveCandleBridge(Map.of(KEY,1L),(keys,minute)->java.util.List.of(
                    new MindEquityDataSource.Minute(KEY,minute,PRICE,PRICE,PRICE,PRICE,100)),agg,clock,calendar,()->true)){
                for(int i=0;i<5;i++){
                    Instant now=OPEN.plusSeconds((i+1)*60+4);
                    clock.now.set(now);
                    var tick=new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L);
                    long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                    while(bridge.progress().received()<i+1&&System.nanoTime()<deadline){
                        bridge.onTick(tick);
                        Thread.sleep(2);
                    }
                    assertEquals(i+1,bridge.progress().received());
                    bridge.onTick(tick);
                }
                assertTrue(seen.await(5,TimeUnit.SECONDS));
                assertEquals(500,context.get().candles().getFirst().volume());
                assertEquals(5,bridge.progress().rounds());
                assertEquals(0,bridge.progress().missing());
                var latency=bridge.progress().minuteCloseToReceipt();
                assertEquals(5,latency.samples());
                assertEquals(4000L,latency.maxMs());
                assertEquals(5000L,latency.p99UpperBoundMs());
                assertTrue(bridge.progress().tradeToReceipt().samples()>=5);
                assertEquals(0L,bridge.progress().tradeToReceipt().maxMs());
            }
        }
    }

    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!condition.getAsBoolean()&&System.nanoTime()<deadline)Thread.sleep(2);
        assertTrue(condition.getAsBoolean(),"condition not met");
    }

    @Test void retriesOnlyMissingKeysWithinMinuteWithoutDuplicatingAcceptedBars() throws Exception {
        String second="NSE_EQ|INE000A00001";
        var clock=new MutableClock();
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
        var calls=new java.util.concurrent.CopyOnWriteArrayList<java.util.List<String>>();
        try(var pipeline=new MindLiveIntradayPipeline(1500,Set.of(1L,2L),1,16,c->{})){
            var agg=new MindLiveBarAggregator(Map.of(
                    1L,new MindLiveBarAggregator.Listing(1,"RELIANCE-EQ","T1",UUID.randomUUID()),
                    2L,new MindLiveBarAggregator.Listing(2,"SECOND-EQ","T2",UUID.randomUUID())),pipeline);
            try(var bridge=new MindLiveCandleBridge(Map.of(KEY,1L,second,2L),(keys,minute)->{
                calls.add(java.util.List.copyOf(keys));
                String returned=calls.size()==1?KEY:second;
                return java.util.List.of(new MindEquityDataSource.Minute(returned,minute,PRICE,PRICE,PRICE,PRICE,100));
            },agg,clock,calendar,()->true)){
                Instant now=OPEN.plusSeconds(64);clock.now.set(now);
                bridge.onTick(new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L));
                await(()->bridge.progress().missing()==1);
                bridge.onTick(new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L));
                assertEquals(1,calls.size());
                Instant retry=now.plusSeconds(6);clock.now.set(retry);
                await(()->{
                    bridge.onTick(new MindEquityDataSource.Tick(1,KEY,retry,retry,retry,PRICE,100L));
                    return bridge.progress().recovered()==1;
                });
                assertEquals(java.util.List.of(second),calls.get(1));
                assertEquals(2,bridge.progress().received());
                assertEquals(0,bridge.progress().missing());
                assertEquals(1,bridge.progress().retryRounds());
                assertEquals(0,pipeline.progress().duplicates());
            }
        }
    }

    @Test void doesNotAcceptProviderResponseAfterMinuteRollsOver() throws Exception {
        var clock=new MutableClock();
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
        try(var pipeline=new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,c->{})){
            var agg=new MindLiveBarAggregator(Map.of(1L,new MindLiveBarAggregator.Listing(1,"RELIANCE-EQ","T1",UUID.randomUUID())),pipeline);
            try(var bridge=new MindLiveCandleBridge(Map.of(KEY,1L),(keys,minute)->{
                clock.now.set(OPEN.plusSeconds(124));
                return java.util.List.of(new MindEquityDataSource.Minute(KEY,minute,PRICE,PRICE,PRICE,PRICE,100));
            },agg,clock,calendar,()->true)){
                Instant now=OPEN.plusSeconds(64);clock.now.set(now);
                bridge.onTick(new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L));
                await(()->bridge.progress().missing()==1);
                assertEquals(0,bridge.progress().received());
                assertEquals(0,pipeline.progress().accepted());
            }
        }
    }
    @Test void missingEntireMinuteRecoversPrefixWithoutReplayingStaleBars() throws Exception {
        var clock=new MutableClock();
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
        var contexts=new java.util.concurrent.CopyOnWriteArrayList<ScanContext>();
        try(var pipeline=new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,contexts::add)){
            var agg=new MindLiveBarAggregator(Map.of(1L,new MindLiveBarAggregator.Listing(1,"RELIANCE-EQ","T1",UUID.randomUUID())),pipeline);
            try(var bridge=new MindLiveCandleBridge(Map.of(KEY,1L),
                (keys,minute)->java.util.List.of(new MindEquityDataSource.Minute(KEY,minute,PRICE,PRICE,PRICE,PRICE,100)),
                (key,through,observed)->java.util.stream.LongStream.rangeClosed(0,java.time.Duration.between(OPEN,through).toMinutes())
                    .mapToObj(n->new MindEquityDataSource.Minute(key,OPEN.plusSeconds(n*60),PRICE,PRICE,PRICE,PRICE,100)).toList(),
                agg,clock,calendar,()->true)){
                // First event arrives at the close of the third five-minute bar.
                Instant now=OPEN.plusSeconds(15*60+4);clock.now.set(now);
                bridge.onTick(new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L));
                await(()->bridge.progress().sessionRecoveries()==1);
                await(()->contexts.size()==1);
                assertEquals(3,contexts.getFirst().candles().size());
                assertEquals(OPEN.plusSeconds(600),contexts.getFirst().candles().getLast().candleTime());
                assertEquals(now,contexts.getFirst().evaluatedAt());
                assertEquals(1,pipeline.progress().accepted());
            }
        }
    }

    @Test void incompleteRecoveredPrefixNeverEvaluates() throws Exception {
        var clock=new MutableClock();
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.isInsideCashSession(any(Instant.class))).thenReturn(true);
        try(var pipeline=new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,c->fail("incomplete prefix evaluated"))){
            var agg=new MindLiveBarAggregator(Map.of(1L,new MindLiveBarAggregator.Listing(1,"RELIANCE-EQ","T1",UUID.randomUUID())),pipeline);
            try(var bridge=new MindLiveCandleBridge(Map.of(KEY,1L),
                (keys,minute)->java.util.List.of(new MindEquityDataSource.Minute(KEY,minute,PRICE,PRICE,PRICE,PRICE,100)),
                (key,through,observed)->java.util.List.of(new MindEquityDataSource.Minute(key,through,PRICE,PRICE,PRICE,PRICE,100)),
                agg,clock,calendar,()->true)){
                Instant now=OPEN.plusSeconds(15*60+4);clock.now.set(now);
                bridge.onTick(new MindEquityDataSource.Tick(1,KEY,now,now,now,PRICE,100L));
                await(()->bridge.progress().missing()==1);
                assertEquals(1,bridge.progress().sessionRecoveryRequests());
                assertEquals(0,bridge.progress().sessionRecoveries());
                assertEquals(0,pipeline.progress().accepted());
            }
        }
    }

}
