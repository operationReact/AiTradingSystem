package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Result;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Session;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Status;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Fixed, descriptive stock-local regime attribution. Not a trade filter.
 * Trend uses the latest 12 returns; relative volatility requires two adjacent 12-return windows.
 * Only bars completed at or before entry are used.
 * Thresholds are research hypotheses, not fitted to the observed holdout.
 */
public final class IntradayEntryRegimeAttribution {
    public static final String VERSION="SESSION_LOCAL_12_RETURN_EFFICIENCY_VOL_RATIO_INDEPENDENT_WARMUP_V2";
    private static final int WINDOW=12;
    private static final MathContext MC=MathContext.DECIMAL128;
    private static final BigDecimal BPS=BigDecimal.valueOf(10000);
    private IntradayEntryRegimeAttribution(){}
    public enum Trend { UP, DOWN, SIDEWAYS, UNKNOWN }
    public enum Volatility { HIGH, NORMAL, LOW, UNKNOWN }
    public record Regime(Trend trend,Volatility volatility) {
        public String key(){return trend.name()+"_"+volatility.name();}
    }
    private static final Regime UNKNOWN=new Regime(Trend.UNKNOWN,Volatility.UNKNOWN);
    public record Bucket(int trades,int wins,BigDecimal netPerShare,BigDecimal meanNetBps){}
    public record Report(String methodology,Map<String,Bucket> buckets) {
        public Report { buckets=Map.copyOf(buckets); }
    }
    /** Caller must supply a validated chronological, same-session candle prefix. */
    public static Regime classify(List<MarketCandle> candles,Instant entry){
        if(candles==null||entry==null)throw new IllegalArgumentException("session and entry required");
        // Session input is already strictly checked by the replay engine.
        // A candle stamped at the entry itself is not complete.
        int end=0;
        while(end<candles.size()&&!candles.get(end).candleTime().plusSeconds(300).isAfter(entry))end++;
        if(end<WINDOW+1)return UNKNOWN;
        int count=end>=2*WINDOW+1?2*WINDOW:WINDOW;
        int start=end-1-count;
        double[] returns=new double[count];
        for(int j=0;j<returns.length;j++){
            double a=candles.get(start+j).close().doubleValue();
            double b=candles.get(start+j+1).close().doubleValue();
            if(!Double.isFinite(a)||!Double.isFinite(b)||a<=0||b<=0)
                throw new IllegalArgumentException("invalid completed close");
            returns[j]=Math.log(b/a);
        }
        double signed=0,path=0;
        for(int j=count-WINDOW;j<count;j++){signed+=returns[j];path+=Math.abs(returns[j]);}
        double efficiency=path==0?0:Math.abs(signed)/path;
        Trend trend=efficiency<0.60||signed==0?Trend.SIDEWAYS:signed>0?Trend.UP:Trend.DOWN;
        if(count==WINDOW)return new Regime(trend,Volatility.UNKNOWN);
        double previous=rms(returns,0),current=rms(returns,WINDOW);
        Volatility vol=previous==0?(current==0?Volatility.NORMAL:Volatility.HIGH)
                :current/previous>=1.5?Volatility.HIGH:current/previous<=2.0/3?Volatility.LOW:Volatility.NORMAL;
        return new Regime(trend,vol);
    }
    private static double rms(double[] values,int start){
        double sum=0;
        for(int j=start;j<start+WINDOW;j++)sum+=values[j]*values[j];
        return Math.sqrt(sum/WINDOW);
    }
    private static final class Acc {
        int trades,wins;
        BigDecimal net=BigDecimal.ZERO,bps=BigDecimal.ZERO;
    }
    public static Report summarize(Result result,List<Session> sessions){
        if(result==null||result.status()!=Status.COMPLETE||sessions==null)
            throw new IllegalArgumentException("complete replay and sessions required");
        var byDate=new HashMap<LocalDate,List<MarketCandle>>();
        for(var s:sessions)if(byDate.put(s.date(),s.candles())!=null)
            throw new IllegalArgumentException("duplicate session");
        if(byDate.size()!=result.sessions())throw new IllegalArgumentException("session count mismatch");
        var accum=new TreeMap<String,Acc>();
        for(var t:result.trades()){
            var bars=byDate.get(t.session());
            if(bars==null||t.entryBar()==null||t.entryPrice()==null||t.entryPrice().signum()<=0
                    ||bars.stream().noneMatch(b->b.candleTime().equals(t.entryBar())))
                throw new IllegalArgumentException("trade entry not in replay session");
            var a=accum.computeIfAbsent(classify(bars,t.entryBar()).key(),k->new Acc());
            a.trades++;
            if(t.netPnl().signum()>0)a.wins++;
            a.net=a.net.add(t.netPnl());
            a.bps=a.bps.add(t.netPnl().multiply(BPS).divide(t.entryPrice(),MC));
        }
        var buckets=new TreeMap<String,Bucket>();
        accum.forEach((k,a)->buckets.put(k,new Bucket(a.trades,a.wins,a.net,a.bps.divide(BigDecimal.valueOf(a.trades),MC))));
        return new Report(VERSION,buckets);
    }
}
