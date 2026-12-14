package in.aitradingsystem.backtest;

import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Result;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Trade;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Status;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Chronological stability assessment of unchanged, session-local rules.
 * Reuses the reconciled trade ledger: positions never cross sessions, so
 * slicing by session is equivalent to replaying those dates independently.
 * No parameter fitting, adaptive filtering or certification is performed.
 */
public final class IntradayChronologicalValidation {
    public static final String VERSION="FIXED_RULE_EXPANDING_HISTORY_V1";
    public static final int MIN_INITIAL_DEVELOPMENT_TRADES=500;
    public static final int MIN_TOTAL_HOLDOUT_TRADES=200;
    public static final int MIN_FOLDS=5;
    public static final int MAX_FOLDS=10;
    public static final int MIN_SESSIONS_PER_FOLD=20;
    private static final MathContext MC=MathContext.DECIMAL128;
    private static final BigDecimal BPS=BigDecimal.valueOf(10000);
    private IntradayChronologicalValidation(){}
    public enum Assessment {
        INSUFFICIENT_FOLDS, INSUFFICIENT_TRADE_SAMPLE, NON_POSITIVE_INITIAL_DEVELOPMENT,
        UNSTABLE_HOLDOUT, CONSISTENT_UNCERTIFIED
    }
    public record Performance(int trades,BigDecimal netPerShare,BigDecimal meanNetBps){}
    public record Fold(int number,int developmentSessions,LocalDate developmentThrough,
            LocalDate holdoutFrom,LocalDate holdoutThrough,int holdoutSessions,
            Performance development,Performance holdout){}
    public record Report(String methodology,int minimumInitialDevelopmentTrades,int minimumTotalHoldoutTrades,
            int minimumFolds,int minimumSessionsPerFold,Performance initialDevelopment,
            Performance pooledHoldout,int positiveHoldoutFolds,Assessment assessment,List<Fold> folds){
        public Report{folds=List.copyOf(folds);}
    }
    private static final class Totals {
        int count;
        BigDecimal net=BigDecimal.ZERO,bps=BigDecimal.ZERO;
        void add(Trade t){
            if(t.entryPrice()==null||t.entryPrice().signum()<=0||t.netPnl()==null)
                throw new IllegalArgumentException("invalid execution ledger");
            count++;
            net=net.add(t.netPnl());
            bps=bps.add(t.netPnl().multiply(BPS).divide(t.entryPrice(),MC));
        }
        void add(Totals t){count+=t.count;net=net.add(t.net);bps=bps.add(t.bps);}
        Performance snapshot(){
            return new Performance(count,net,count==0?null:bps.divide(BigDecimal.valueOf(count),MC));
        }
    }
    public static Report assess(List<LocalDate> dates,int split,Result development,Result holdout){
        if(dates==null||split<60||dates.size()-split<MIN_SESSIONS_PER_FOLD
                ||development==null||holdout==null||development.status()!=Status.COMPLETE
                ||holdout.status()!=Status.COMPLETE||development.sessions()!=split
                ||holdout.sessions()!=dates.size()-split)
            throw new IllegalArgumentException("complete chronological partitions required");
        var indices=new HashMap<LocalDate,Integer>();
        var sessions=new ArrayList<Totals>(dates.size());
        LocalDate previous=null;
        for(int i=0;i<dates.size();i++){
            var date=dates.get(i);
            if(date==null||previous!=null&&!date.isAfter(previous))
                throw new IllegalArgumentException("nonchronological session calendar");
            indices.put(date,i);
            sessions.add(new Totals());
            previous=date;
        }
        collect(development,0,split,indices,sessions);
        collect(holdout,split,dates.size(),indices,sessions);
        var expanding=new Totals();
        for(int i=0;i<split;i++)expanding.add(sessions.get(i));
        var initial=expanding.snapshot();
        var pooled=new Totals();
        int remaining=dates.size()-split;
        int cycles=Math.min(MAX_FOLDS,remaining/MIN_SESSIONS_PER_FOLD);
        int base=remaining/cycles,extra=remaining%cycles;
        var folds=new ArrayList<Fold>(cycles);
        int start=split,positive=0;
        for(int k=0;k<cycles;k++){
            int end=start+base+(k<extra?1:0);
            var next=new Totals();
            for(int i=start;i<end;i++)next.add(sessions.get(i));
            var perf=next.snapshot();
            if(positive(perf))positive++;
            folds.add(new Fold(k+1,start,dates.get(start-1),dates.get(start),dates.get(end-1),
                    end-start,expanding.snapshot(),perf));
            pooled.add(next);
            expanding.add(next);
            start=end;
        }
        var total=pooled.snapshot();
        var status=cycles<MIN_FOLDS?Assessment.INSUFFICIENT_FOLDS:
            initial.trades()<MIN_INITIAL_DEVELOPMENT_TRADES||total.trades()<MIN_TOTAL_HOLDOUT_TRADES
                    ?Assessment.INSUFFICIENT_TRADE_SAMPLE:
            !positive(initial)?Assessment.NON_POSITIVE_INITIAL_DEVELOPMENT:
            positive!=cycles||!positive(total)?Assessment.UNSTABLE_HOLDOUT:
            Assessment.CONSISTENT_UNCERTIFIED;
        return new Report(VERSION,MIN_INITIAL_DEVELOPMENT_TRADES,MIN_TOTAL_HOLDOUT_TRADES,
                MIN_FOLDS,MIN_SESSIONS_PER_FOLD,initial,total,positive,status,folds);
    }
    private static boolean positive(Performance p){
        return p.trades()>0&&p.netPerShare().signum()>0&&p.meanNetBps().signum()>0;
    }
    private static void collect(Result result,int start,int end,HashMap<LocalDate,Integer> indices,
            List<Totals> sessions){
        // Existing engine validates accounting before calling this method.
        // Reject misplaced or out-of-order trades instead of moving them into another fold.
        int last=start;
        java.time.Instant priorEntry=null;
        for(var t:result.trades()){
            var index=indices.get(t.session());
            if(index==null||index<start||index>=end||index<last||t.entryBar()==null
                    ||(priorEntry!=null&&!t.entryBar().isAfter(priorEntry)))
                throw new IllegalArgumentException("trade outside chronological partition or duplicate entry");
            sessions.get(index).add(t);
            last=index;
            priorEntry=t.entryBar();
        }
    }
}
