package in.aitradingsystem.mind;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** MM-05.3 descriptive ranking of authorized research evidence, not forward
 * expected returns. No account, live prices, external calls or execution.
 * Separate incompatible products/horizons/regimes/cost cohorts/revisions/bar windows.
 * Development edge orders candidates; holdout only gates the pre-existing evidence. */
public final class MindResearchOpportunityRanker {
    private MindResearchOpportunityRanker(){}
    public static final String VERSION="COMPARABLE_DEVELOPMENT_NET_BPS_V1";
    public record Group(MindResearchOpportunity.Product product,MindResearchOpportunity.Horizon horizon,
            String regime,String methodology,String costCohort,String evidenceRevision,Instant validUntil){}
    public enum Reason { EXPIRED_OR_FUTURE, DUPLICATE_EVIDENCE, CONFLICTING_DIRECTIONS }
    public record Ranked(Group group,int rank,MindResearchOpportunity opportunity){}
    public record Rejected(MindResearchOpportunity opportunity,Reason reason){}
    public record Report(Instant asOf,List<Ranked> ranked,List<Rejected> rejected){
        public Report{ranked=List.copyOf(ranked);rejected=List.copyOf(rejected);}
        public String methodology(){return VERSION;}
        public boolean canAuthorizeCapital(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    private record Instrument(MindResearchOpportunity.Product product,MindResearchOpportunity.Horizon horizon,
                              long id){}
    private record Key(Group group,long instrumentId,String strategyId,MindResearchOpportunity.Direction direction){}
    private static Group group(MindResearchOpportunity o){
        return new Group(o.product(),o.horizon(),o.regime(),o.methodology(),o.costCohort(),o.evidenceRevision(),o.validUntil());
    }
    private static Instrument instrument(MindResearchOpportunity o){
        return new Instrument(o.product(),o.horizon(),o.instrumentId());
    }
    private static Key key(MindResearchOpportunity o){
        return new Key(group(o),o.instrumentId(),o.strategyId(),o.direction());
    }
    private static final Comparator<Group> GROUP_ORDER=Comparator.comparing(Group::product)
        .thenComparing(Group::horizon).thenComparing(Group::regime).thenComparing(Group::methodology)
        .thenComparing(Group::costCohort).thenComparing(Group::evidenceRevision).thenComparing(Group::validUntil);
    private static final Comparator<MindResearchOpportunity> ORDER=Comparator.comparing(
        MindResearchOpportunity::developmentMeanNetBps,Comparator.reverseOrder())
        .thenComparing(MindResearchOpportunity::developmentTrades,Comparator.reverseOrder())
        .thenComparing(MindResearchOpportunity::symbol).thenComparingLong(MindResearchOpportunity::instrumentId)
        .thenComparingInt(MindResearchOpportunity::developmentRank)
        .thenComparing(MindResearchOpportunity::strategyId).thenComparing(MindResearchOpportunity::direction);
    public static Report rank(Instant cutoff,List<MindResearchOpportunity> opportunities){
        Objects.requireNonNull(cutoff);
        if(opportunities==null||opportunities.size()>4500)throw new IllegalArgumentException("Bounded research snapshot required");
        var sorted=List.copyOf(opportunities).stream().sorted(Comparator.comparing(
            MindResearchOpportunityRanker::group,GROUP_ORDER).thenComparing(ORDER)).toList();
        var valid=sorted.stream().filter(o->o.validAt(cutoff)).toList();
        var counts=valid.stream().collect(Collectors.groupingBy(MindResearchOpportunityRanker::key,Collectors.counting()));
        var directions=valid.stream().collect(Collectors.groupingBy(MindResearchOpportunityRanker::instrument,
            Collectors.mapping(MindResearchOpportunity::direction,Collectors.toSet())));
        var groups=new TreeMap<Group,List<MindResearchOpportunity>>(GROUP_ORDER);
        var rejected=new ArrayList<Rejected>();
        for(var o:sorted){
            Reason reason=!o.validAt(cutoff)?Reason.EXPIRED_OR_FUTURE
                    :directions.get(instrument(o)).size()>1?Reason.CONFLICTING_DIRECTIONS
                    :counts.get(key(o))>1?Reason.DUPLICATE_EVIDENCE:null;
            if(reason!=null)rejected.add(new Rejected(o,reason));
            else groups.computeIfAbsent(group(o),k->new ArrayList<>()).add(o);
        }
        var ranked=new ArrayList<Ranked>();
        groups.forEach((g,items)->{
            for(int i=0;i<items.size();i++)ranked.add(new Ranked(g,i+1,items.get(i)));
        });
        return new Report(cutoff,ranked,rejected);
    }
}
