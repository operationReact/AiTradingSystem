package in.aitradingsystem.scanner;

import java.time.Duration;
import java.time.Instant;

/** Bounded per-runtime latency histogram. Percentiles are upper bounds, not exact quantiles.
 * Unavailable/negative timestamps are counted separately, never presented as zero delay.
 * No raw ticks, symbols or credentials are retained.
 */
public final class MindLatencyHistogram {
    private static final long[] BOUNDS_MS={1,5,10,25,50,100,250,500,1000,2000,3000,5000,10000,15000,30000,60000};
    private final long[] buckets=new long[BOUNDS_MS.length+1];
    private long samples,invalid,maxMs;
    public record Snapshot(long samples,long invalid,Long p50UpperBoundMs,Long p95UpperBoundMs,
            Long p99UpperBoundMs,Long maxMs) {}

    public void recordBetween(Instant from,Instant to){
        if(from==null||to==null||to.isBefore(from)){reject();return;}
        try{recordNanos(Duration.between(from,to).toNanos());}
        catch(ArithmeticException overflow){reject();}
    }
    public synchronized void recordNanos(long nanos){
        if(nanos<0){invalid++;return;}
        long ms=nanos/1_000_000L+(nanos%1_000_000L==0?0:1);
        int i=0;
        while(i<BOUNDS_MS.length&&ms>BOUNDS_MS[i])i++;
        buckets[i]++;samples++;maxMs=Math.max(maxMs,ms);
    }
    private synchronized void reject(){invalid++;}
    private Long quantile(double fraction){
        if(samples==0)return null;
        long target=(long)Math.ceil(samples*fraction),seen=0;
        for(int i=0;i<buckets.length;i++){
            seen+=buckets[i];
            if(seen>=target)return i<BOUNDS_MS.length?BOUNDS_MS[i]:maxMs;
        }
        throw new IllegalStateException("inconsistent histogram");
    }
    public synchronized Snapshot snapshot(){
        return new Snapshot(samples,invalid,quantile(.50),quantile(.95),quantile(.99),samples==0?null:maxMs);
    }
}
