package in.aitradingsystem.backtest;

import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.ExitReason;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Result;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Status;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.EnumMap;
import java.util.Map;

/** Descriptive diagnostics for an unchanged chronological replay partition.
 * Gross returns already include modeled adverse slippage. Normalized returns
 * are equal-weight per-trade basis points, not portfolio or compounded returns.
 * The fee counterfactual holds fills fixed and changes no signals or positions.
 */
public final class IntradayReplayDiagnostics {
    private static final MathContext MC=MathContext.DECIMAL128;
    private static final BigDecimal BPS=BigDecimal.valueOf(10000);
    private IntradayReplayDiagnostics(){}
    public record Summary(int signals,int trades,int skippedEntries,
            int grossPositiveTrades,int feeErasedTrades,
            BigDecimal meanGrossBps,BigDecimal meanFeeBps,BigDecimal meanNetBps,
            BigDecimal tradedNotionalPerShare,
            Map<ExitReason,Integer> exits, IntradayEntryRegimeAttribution.Report entryRegimes) {
        public Summary { exits=Map.copyOf(exits); }
    }
    public static Summary summarize(Result result){
        return summarize(result,null);
    }
    public static Summary summarize(Result result,java.util.List<in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Session> sessions){
        if(result==null||result.status()!=Status.COMPLETE)
            throw new IllegalArgumentException("complete replay required");
        var exits=new EnumMap<ExitReason,Integer>(ExitReason.class);
        for(var reason:ExitReason.values())exits.put(reason,0);
        BigDecimal gross=BigDecimal.ZERO,fees=BigDecimal.ZERO,net=BigDecimal.ZERO,turnover=BigDecimal.ZERO;
        int grossPositive=0,feeErased=0;
        for(var t:result.trades()){
            if(t.entryPrice()==null||t.entryPrice().signum()<=0||t.exitPrice()==null
                    ||t.exitPrice().signum()<=0||t.exitReason()==null)
                throw new IllegalArgumentException("invalid execution ledger");
            gross=gross.add(t.grossPnl().multiply(BPS).divide(t.entryPrice(),MC));
            fees=fees.add(t.fees().multiply(BPS).divide(t.entryPrice(),MC));
            net=net.add(t.netPnl().multiply(BPS).divide(t.entryPrice(),MC));
            turnover=turnover.add(t.entryPrice()).add(t.exitPrice());
            if(t.grossPnl().signum()>0){
                grossPositive++;
                if(t.netPnl().signum()<=0)feeErased++;
            }
            exits.merge(t.exitReason(),1,Integer::sum);
        }
        int count=result.trades().size();
        return new Summary(result.signals(),count,result.skippedEntries(),grossPositive,feeErased,
                mean(gross,count),mean(fees,count),mean(net,count),turnover,exits,
                sessions==null?null:IntradayEntryRegimeAttribution.summarize(result,sessions));
    }
    private static BigDecimal mean(BigDecimal total,int count){
        return count==0?null:total.divide(BigDecimal.valueOf(count),MC);
    }
}
