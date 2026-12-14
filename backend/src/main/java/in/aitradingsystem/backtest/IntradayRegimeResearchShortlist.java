package in.aitradingsystem.backtest;

import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Batch;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Evaluation;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Status;
import in.aitradingsystem.backtest.IntradayEntryRegimeAttribution.Bucket;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Descriptive, frozen development-only ranking of strategy/regime candidates.
 * Holdout outcomes cannot select, rerank or replace a candidate. This is not
 * a filtered replay, portfolio result, adaptive live selector or certification.
 */
public final class IntradayRegimeResearchShortlist {
    private IntradayRegimeResearchShortlist(){}
    public static final String VERSION="REGIME_DEVELOPMENT_MEAN_NET_BPS_V1";
    public enum ReportStatus { COMPLETE_UNCERTIFIED, MISSING_REGIME_EVIDENCE }
    public enum HoldoutStatus { INSUFFICIENT_TRADES, NON_POSITIVE_NET, POSITIVE_NET_UNCERTIFIED }
    public record Candidate(String regime,int developmentRank,String strategyId,Direction direction,
            Bucket development,Bucket holdout,HoldoutStatus holdoutStatus){}
    public record Report(String methodology,String regimeMethodology,int limitPerRegime,
            int minimumDevelopmentTrades,int minimumHoldoutTrades,ReportStatus status,List<Candidate> candidates){
        public Report{candidates=List.copyOf(candidates);}
    }
    private record DevelopmentCandidate(Evaluation evaluation,Bucket bucket){}
    public static Report select(Batch batch,int limit,int minimumDevelopmentTrades,int minimumHoldoutTrades){
        if(batch==null||batch.status()!=Status.COMPLETE_UNCERTIFIED
                ||batch.developmentSessions()<60||batch.holdoutSessions()<20
                ||limit<1||limit>10||minimumDevelopmentTrades<30||minimumHoldoutTrades<10)
            throw new IllegalArgumentException("Complete research batch and preliminary sample gates required");
        var groups=new TreeMap<String,List<DevelopmentCandidate>>();
        for(var e:batch.evaluations()){
            if(!validReport(e.developmentDiagnostics(),e.development().trades())
                    ||!validReport(e.holdoutDiagnostics(),e.holdout().trades()))
                return report(limit,minimumDevelopmentTrades,minimumHoldoutTrades,ReportStatus.MISSING_REGIME_EVIDENCE,List.of());
            for(var entry:e.developmentDiagnostics().entryRegimes().buckets().entrySet()){
                String regime=entry.getKey();
                var b=entry.getValue();
                // Never select a trade while trend is still unclassified.
                // Known trend with unknown relative volatility stays a separate bucket.
                if(regime.startsWith("UNKNOWN_")||b.trades()<minimumDevelopmentTrades
                        ||b.netPerShare().signum()<=0||b.meanNetBps().signum()<=0)continue;
                groups.computeIfAbsent(regime,k->new ArrayList<>()).add(new DevelopmentCandidate(e,b));
            }
        }
        var result=new ArrayList<Candidate>();
        for(var group:groups.entrySet()){
            var selected=group.getValue().stream()
                    .sorted(Comparator.<DevelopmentCandidate,BigDecimal>comparing(c->c.bucket().meanNetBps()).reversed()
                            .thenComparing(Comparator.comparingInt((DevelopmentCandidate c)->c.bucket().trades()).reversed())
                            .thenComparing(c->c.evaluation().strategyId()).thenComparing(c->c.evaluation().direction()))
                    .limit(limit).toList();
            for(int i=0;i<selected.size();i++){
                var c=selected.get(i);var e=c.evaluation();
                var hold=e.holdoutDiagnostics().entryRegimes().buckets().get(group.getKey());
                var status=hold==null||hold.trades()<minimumHoldoutTrades?HoldoutStatus.INSUFFICIENT_TRADES:
                    hold.netPerShare().signum()<=0||hold.meanNetBps().signum()<=0?HoldoutStatus.NON_POSITIVE_NET:
                    HoldoutStatus.POSITIVE_NET_UNCERTIFIED;
                result.add(new Candidate(group.getKey(),i+1,e.strategyId(),e.direction(),c.bucket(),hold,status));
            }
        }
        return report(limit,minimumDevelopmentTrades,minimumHoldoutTrades,ReportStatus.COMPLETE_UNCERTIFIED,result);
    }
    private static boolean validReport(IntradayReplayDiagnostics.Summary diagnostics,int trades){
        if(diagnostics==null||diagnostics.trades()!=trades||diagnostics.entryRegimes()==null
                ||!IntradayEntryRegimeAttribution.VERSION.equals(diagnostics.entryRegimes().methodology()))return false;
        long count=0;
        for(var e:diagnostics.entryRegimes().buckets().entrySet()){
            var b=e.getValue();
            boolean recognized=false;
            for(var t:IntradayEntryRegimeAttribution.Trend.values())
                for(var v:IntradayEntryRegimeAttribution.Volatility.values())
                    if(e.getKey().equals(t.name()+"_"+v.name()))recognized=true;
            if(!recognized||b.trades()<=0||b.wins()<0||b.wins()>b.trades()
                    ||b.netPerShare()==null||b.meanNetBps()==null)return false;
            count+=b.trades();
        }
        return count==trades;
    }
    private static Report report(int limit,int development,int holdout,ReportStatus status,List<Candidate> candidates){
        return new Report(VERSION,IntradayEntryRegimeAttribution.VERSION,limit,development,holdout,status,candidates);
    }
}
