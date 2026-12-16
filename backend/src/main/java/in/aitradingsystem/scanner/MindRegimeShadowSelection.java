package in.aitradingsystem.scanner;

import in.aitradingsystem.backtest.IntradayEntryRegimeAttribution;
import in.aitradingsystem.backtest.IntradayRegimeResearchShortlist;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Read-only comparison of a validated current candle prefix against historical
 * development-ranked strategy/direction candidates. No orders, evaluator suppression,
 * provider access, or authentication. The caller must bind the batch to the same
 * instrument, source rights, owner and version before any runtime integration.
 */
public final class MindRegimeShadowSelection {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    public enum Status { INVALID_CONTEXT, UNKNOWN_TREND, EVIDENCE_UNAVAILABLE, COMPLETE_UNCERTIFIED }
    public record Candidate(String strategyId, IntradayDirectionalResearchScanner.Direction direction,
                            int developmentRank, IntradayRegimeResearchShortlist.HoldoutStatus holdoutStatus){}
    public record Reading(Status status,String regime,String methodology,List<Candidate> candidates){
        public Reading{candidates=List.copyOf(candidates);}
    }

    public Reading compare(ScanContext context,IntradayResearchBatchBacktestService.Batch batch,
                           Instant evidenceAvailableAt){
        var prepared=IntradayDirectionalResearchScanner.prepare(context);
        if(prepared==null)return empty(Status.INVALID_CONTEXT,null);
        var validated=prepared.context();
        // Live prefix availability must be known at decision time. Historical replay's
        // separate source verification remains untouched.
        for(var bar:validated.candles()){
            if(bar.fetchedAt()==null||bar.fetchedAt().isAfter(validated.evaluatedAt())
                    ||bar.fetchedAt().isBefore(bar.candleTime().plusSeconds(300)))
                return empty(Status.INVALID_CONTEXT,null);
        }
        var regime=IntradayEntryRegimeAttribution.classify(validated.candles(),validated.evaluatedAt());
        String key=regime.key();
        if(regime.trend()==IntradayEntryRegimeAttribution.Trend.UNKNOWN)return empty(Status.UNKNOWN_TREND,key);
        if(batch==null||batch.status()!=IntradayResearchBatchBacktestService.Status.COMPLETE_UNCERTIFIED
                ||!Objects.equals(validated.tradingSymbol(),batch.symbol())||batch.to()==null
                ||!batch.to().isBefore(validated.evaluatedAt().atZone(INDIA).toLocalDate())
                ||evidenceAvailableAt==null||evidenceAvailableAt.isAfter(validated.evaluatedAt())
                ||!evidenceAvailableAt.atZone(INDIA).toLocalDate().isAfter(batch.to()))
            return empty(Status.EVIDENCE_UNAVAILABLE,key);
        try{
            var known=new IntradayDirectionalResearchScanner().definitions();
            var seen=new HashSet<String>();
            for(var e:batch.evaluations()){
                if(e.strategyId()==null||e.direction()==null||!seen.add(e.strategyId()+":"+e.direction())
                        ||known.stream().noneMatch(d->d.strategyId().equals(e.strategyId())&&d.directions().contains(e.direction())))
                    return empty(Status.EVIDENCE_UNAVAILABLE,key);
            }
            if(seen.size()!=known.stream().mapToInt(d->d.directions().size()).sum())
                return empty(Status.EVIDENCE_UNAVAILABLE,key);
            // Recompute fixed development ranks from the supplied diagnostics rather
            // than trust an attached shortlist. Holdout results cannot alter ranks.
            var report=IntradayRegimeResearchShortlist.select(batch,3,30,10);
            if(report.status()!=IntradayRegimeResearchShortlist.ReportStatus.COMPLETE_UNCERTIFIED)
                return empty(Status.EVIDENCE_UNAVAILABLE,key);
            var candidates=report.candidates().stream().filter(c->key.equals(c.regime()))
                    .map(c->new Candidate(c.strategyId(),c.direction(),c.developmentRank(),c.holdoutStatus())).toList();
            return new Reading(Status.COMPLETE_UNCERTIFIED,key,IntradayEntryRegimeAttribution.VERSION,candidates);
        }catch(RuntimeException malformed){
            return empty(Status.EVIDENCE_UNAVAILABLE,key);
        }
    }
    private static Reading empty(Status status,String regime){
        return new Reading(status,regime,IntradayEntryRegimeAttribution.VERSION,List.of());
    }
}
