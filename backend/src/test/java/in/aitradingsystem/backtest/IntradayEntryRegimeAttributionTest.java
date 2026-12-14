package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayEntryRegimeAttributionTest {
    private static final Instant OPEN=Instant.parse("2026-07-01T03:45:00Z");
    private static final LocalDate DATE=LocalDate.of(2026,7,1);
    private static BigDecimal n(double p){return BigDecimal.valueOf(p);}
    private static MarketCandle bar(int i,double p){
        return new MarketCandle(i,1,"NSE","TEST-EQ","1",null,"FIVE_MINUTE",OPEN.plusSeconds(i*300L),
                n(p),n(p),n(p),n(p),100,"fixture",OPEN);
    }
    private static ArrayList<MarketCandle> trend(double step){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<40;i++)bars.add(bar(i,100+i*step));
        return bars;
    }
    @Test void usesOnlyCompletedBarsAndNeverCurrentOrFuturePrices(){
        var b=trend(1);
        var entry=OPEN.plusSeconds(25*300L);
        var a=IntradayEntryRegimeAttribution.classify(b,entry);
        assertEquals(IntradayEntryRegimeAttribution.Trend.UP,a.trend());
        for(int i=25;i<b.size();i++)b.set(i,bar(i,1));
        assertEquals(a,IntradayEntryRegimeAttribution.classify(b,entry));
        assertEquals(IntradayEntryRegimeAttribution.Volatility.UNKNOWN,
                IntradayEntryRegimeAttribution.classify(b,OPEN.plusSeconds(24*300L)).volatility());
    }
    @Test void trendWarmsUpIndependentlyOfVolatility(){
        var b=trend(1);
        var before=IntradayEntryRegimeAttribution.classify(b,OPEN.plusSeconds(12*300L));
        assertEquals(IntradayEntryRegimeAttribution.Trend.UNKNOWN,before.trend());
        assertEquals(IntradayEntryRegimeAttribution.Volatility.UNKNOWN,before.volatility());
        var entry=OPEN.plusSeconds(13*300L);
        var early=IntradayEntryRegimeAttribution.classify(b,entry);
        assertEquals(IntradayEntryRegimeAttribution.Trend.UP,early.trend());
        assertEquals(IntradayEntryRegimeAttribution.Volatility.UNKNOWN,early.volatility());
        assertEquals(IntradayEntryRegimeAttribution.Trend.DOWN,
                IntradayEntryRegimeAttribution.classify(trend(-1),entry).trend());
        assertEquals(IntradayEntryRegimeAttribution.Trend.SIDEWAYS,
                IntradayEntryRegimeAttribution.classify(trend(0),entry).trend());
        for(int i=13;i<b.size();i++)b.set(i,bar(i,1));
        assertEquals(early,IntradayEntryRegimeAttribution.classify(b,entry));
        var full=IntradayEntryRegimeAttribution.classify(trend(1),OPEN.plusSeconds(25*300L));
        assertEquals(IntradayEntryRegimeAttribution.Trend.UP,full.trend());
        assertNotEquals(IntradayEntryRegimeAttribution.Volatility.UNKNOWN,full.volatility());
    }
    @Test void identifiesDowntrendFlatAndRelativeHighVolatility(){
        var entry=OPEN.plusSeconds(25*300L);
        assertEquals(IntradayEntryRegimeAttribution.Trend.DOWN,
                IntradayEntryRegimeAttribution.classify(trend(-1),entry).trend());
        assertEquals(IntradayEntryRegimeAttribution.Trend.SIDEWAYS,
                IntradayEntryRegimeAttribution.classify(trend(0),entry).trend());
        var b=trend(0);
        for(int i=13;i<25;i++)b.set(i,bar(i,i%2==0?100:110));
        assertEquals(IntradayEntryRegimeAttribution.Volatility.HIGH,
                IntradayEntryRegimeAttribution.classify(b,entry).volatility());
    }
    @Test void aggregatesTradeBucketsWithoutChangingResults(){
        var bars=trend(1);
        var entry=OPEN.plusSeconds(25*300L);
        var t=new Trade(DATE,entry,entry,entry.plusSeconds(300),Direction.LONG,n(125),n(127),
                n(124),n(127),ExitReason.TARGET,n(2),n(1),n(1));
        var r=new Result(Status.COMPLETE,1,1,0,List.of(t),n(2),n(1),n(1));
        var s=IntradayEntryRegimeAttribution.summarize(r,List.of(new Session(DATE,bars)));
        assertEquals(1,s.buckets().values().stream().mapToInt(IntradayEntryRegimeAttribution.Bucket::trades).sum());
        assertEquals(0,n(80).compareTo(s.buckets().values().iterator().next().meanNetBps()));
        assertThrows(IllegalArgumentException.class,()->IntradayEntryRegimeAttribution.summarize(r,List.of()));
    }
}
