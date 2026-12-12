package in.aitradingsystem.backtest;

import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Batch;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Evaluation;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.Status;
import java.util.Comparator;
import java.util.List;

/** Pure, preliminary research shortlist. No data access, execution or certification.
 * Freeze the ranking on development data before examining holdout outcomes.
 * Never backfill rejected candidates from the holdout partition.
 */
public final class IntradayResearchShortlist {
    private IntradayResearchShortlist(){}
    public enum HoldoutStatus { INSUFFICIENT_TRADES, NON_POSITIVE_NET, POSITIVE_NET_UNCERTIFIED }
    public record Candidate(int developmentRank, Evaluation evaluation, HoldoutStatus holdoutStatus){}
    public static List<Candidate> select(Batch batch,int limit,int minimumDevelopmentTrades,int minimumHoldoutTrades){
        if(batch==null||batch.status()!=Status.COMPLETE_UNCERTIFIED
                ||batch.developmentSessions()<60||batch.holdoutSessions()<20
                ||limit<1||limit>10||minimumDevelopmentTrades<30||minimumHoldoutTrades<10)
            throw new IllegalArgumentException("Complete research batch and preliminary sample gates required");
        var selected=batch.evaluations().stream()
                .filter(e->e.development().trades()>=minimumDevelopmentTrades&&e.development().netPnlPerShare().signum()>0)
                .sorted(Comparator.<Evaluation,java.math.BigDecimal>comparing(e->e.development().netPnlPerShare()).reversed()
                    .thenComparing(e->e.development().maxRealizedDrawdownPerShare())
                    .thenComparing(Evaluation::strategyId).thenComparing(Evaluation::direction))
                .limit(limit).toList();
        return java.util.stream.IntStream.range(0,selected.size()).mapToObj(i->{
            var e=selected.get(i);
            var status=e.holdout().trades()<minimumHoldoutTrades?HoldoutStatus.INSUFFICIENT_TRADES:
                e.holdout().netPnlPerShare().signum()<=0?HoldoutStatus.NON_POSITIVE_NET:
                HoldoutStatus.POSITIVE_NET_UNCERTIFIED;
            return new Candidate(i+1,e,status);
        }).toList();
    }
}
