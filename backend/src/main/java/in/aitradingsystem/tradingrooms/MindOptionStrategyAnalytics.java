package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import java.util.*;

/**
 * Strategy-level PAPER statistics from closed baskets. Descriptive only:
 * no forecast, no certification and no change to order sizing.
 * A strategy below {@link #MIN_SAMPLE} closed baskets is reported as
 * exploring, whatever its numbers look like.
 */
final class MindOptionStrategyAnalytics {
    private MindOptionStrategyAnalytics() {}
    static final int MIN_SAMPLE=30;

    record Outcome(String strategy,long pnlPaise,long lockedPaise,long feesPaise,Instant closedAt,String regime,long halfSpreadPaise) {
        Outcome(String strategy,long pnlPaise,long lockedPaise,long feesPaise,Instant closedAt){
            this(strategy,pnlPaise,lockedPaise,feesPaise,closedAt,null,0);
        }
    }

    record Metrics(String strategyId,int closed,int wins,int losses,long netPnlPaise,long feesPaise,
                   Double winRate,Double profitFactor,Long expectancyPaise,long maxDrawdownPaise,
                   Double meanReturnOnLocked,Double returnStdev,Double perTradeSharpe,
                   String sampleStatus,boolean liveMoney,String regime,long slippagePaise) {}

    /** Strategy x entry regime; baskets entered before regimes were recorded report regime UNRECORDED. */
    static List<Metrics> byRegime(List<Outcome> outcomes){
        if(outcomes==null||outcomes.isEmpty())return List.of();
        Map<String,List<Outcome>> by=new TreeMap<>();
        for(var o:outcomes){
            if(o==null||o.strategy()==null||o.closedAt()==null)continue;
            by.computeIfAbsent(o.strategy()+"#"+(o.regime()==null?"UNRECORDED":o.regime()),k->new ArrayList<>()).add(o);
        }
        List<Metrics> out=new ArrayList<>();
        by.forEach((k,list)->{var parts=k.split("#",2);out.add(metrics(parts[0],list,parts[1]));});
        return List.copyOf(out);
    }

    record Allocation(String strategyId,double weight,String basis) {}
    /**
     * Advisory virtual-capital weights, not applied to sizing. Strategies with a
     * sufficient sample, positive expectancy, profit factor above 1 and a positive
     * per-trade Sharpe are weighted by that Sharpe; every other strategy keeps an
     * equal exploration floor so nothing is declared a winner on a small sample.
     */
    static List<Allocation> advisoryAllocation(List<Metrics> metrics){
        if(metrics==null||metrics.isEmpty())return List.of();
        final double floor=0.05;
        var raw=new LinkedHashMap<String,Double>();var basis=new HashMap<String,String>();
        for(var m:metrics){
            boolean proven=MIN_SAMPLE<=m.closed()&&m.expectancyPaise()!=null&&m.expectancyPaise()>0
                &&m.profitFactor()!=null&&m.profitFactor()>1&&m.perTradeSharpe()!=null&&m.perTradeSharpe()>0;
            raw.put(m.strategyId(),proven?Math.max(floor,Math.min(1.0,m.perTradeSharpe())):floor);
            basis.put(m.strategyId(),proven?"RISK_ADJUSTED_SAMPLE":"EXPLORATION_FLOOR");
        }
        double total=raw.values().stream().mapToDouble(Double::doubleValue).sum();
        var out=new ArrayList<Allocation>();
        raw.forEach((id,w)->out.add(new Allocation(id,w/total,basis.get(id))));
        return List.copyOf(out);
    }

    static List<Metrics> compute(List<Outcome> outcomes){
        if(outcomes==null||outcomes.isEmpty())return List.of();
        Map<String,List<Outcome>> by=new TreeMap<>();
        for(var o:outcomes){
            if(o==null||o.strategy()==null||o.closedAt()==null)continue;
            by.computeIfAbsent(o.strategy(),k->new ArrayList<>()).add(o);
        }
        List<Metrics> result=new ArrayList<>();
        by.forEach((id,list)->result.add(metrics(id,list,null)));
        return List.copyOf(result);
    }

    static Metrics metrics(String id,List<Outcome> raw){return metrics(id,raw,null);}
    static Metrics metrics(String id,List<Outcome> raw,String regime){
        var list=new ArrayList<>(raw);
        list.sort(Comparator.comparing(Outcome::closedAt));
        int wins=0,losses=0;
        long net=0,fees=0,grossWin=0,grossLoss=0,equity=0,peak=0,drawdown=0,slippage=0;
        List<Double> returns=new ArrayList<>();
        for(var o:list){
            net=Math.addExact(net,o.pnlPaise());
            fees=Math.addExact(fees,Math.max(0,o.feesPaise()));
            slippage=Math.addExact(slippage,Math.max(0,o.halfSpreadPaise()));
            if(o.pnlPaise()>0){wins++;grossWin=Math.addExact(grossWin,o.pnlPaise());}
            else if(o.pnlPaise()<0){losses++;grossLoss=Math.addExact(grossLoss,-o.pnlPaise());}
            equity=Math.addExact(equity,o.pnlPaise());
            peak=Math.max(peak,equity);
            drawdown=Math.max(drawdown,peak-equity);
            if(o.lockedPaise()>0)returns.add((double)o.pnlPaise()/o.lockedPaise());
        }
        int n=list.size();
        Double winRate=n==0?null:(double)wins/n;
        // No losses means the ratio is undefined, not infinite.
        Double profitFactor=grossLoss==0?null:(double)grossWin/grossLoss;
        Long expectancy=n==0?null:Math.round((double)net/n);
        Double mean=null,stdev=null,sharpe=null;
        if(!returns.isEmpty()){
            double m=returns.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            mean=m;
            if(returns.size()>=2){
                double var=returns.stream().mapToDouble(r->(r-m)*(r-m)).sum()/(returns.size()-1);
                stdev=Math.sqrt(var);
                if(stdev>0)sharpe=m/stdev;
            }
        }
        String status=n<MIN_SAMPLE?"EXPLORING_INSUFFICIENT_SAMPLE":"SAMPLE_SUFFICIENT_FOR_REVIEW";
        return new Metrics(id,n,wins,losses,net,fees,winRate,profitFactor,expectancy,drawdown,mean,stdev,sharpe,status,false,regime,slippage);
    }
}
