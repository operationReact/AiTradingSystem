package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxMindEquityLiveFeed;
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
                    new UpstoxAnalyticsSource.EquityMinute(KEY,minute,PRICE,PRICE,PRICE,PRICE,100)),agg,clock,calendar,()->true)){
                for(int i=0;i<5;i++){
                    Instant now=OPEN.plusSeconds((i+1)*60+4);
                    clock.now.set(now);
                    var tick=new UpstoxMindEquityLiveFeed.Tick(1,KEY,now,now,now,PRICE,100L);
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
            }
        }
    }
}
