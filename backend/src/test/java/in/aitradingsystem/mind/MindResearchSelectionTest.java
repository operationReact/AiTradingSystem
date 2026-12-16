package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.mind.MindResearchOpportunity.*;
import static in.aitradingsystem.mind.MindResearchSelection.*;

class MindResearchSelectionTest {
    private static final Instant NOW = Instant.parse("2026-12-16T05:00:00Z");
    private final Scope paper = new Scope("owner","A",Mode.PAPER);
    private final Scope live = new Scope("owner","A",Mode.LIVE);
    private final Scope other = new Scope("other","A",Mode.PAPER);
    private MindResearchOpportunity item(long id, String strategy, long dev, String cohort) {
        return new MindResearchOpportunity(Product.EQUITY,Horizon.INTRADAY,Direction.LONG,id,
                "TEST"+id,strategy,NOW.minusSeconds(1),NOW.plusSeconds(30),"UP_NORMAL",
                "regime-v1",cohort,"a".repeat(40),NOW.minusSeconds(100),1,40,
                BigDecimal.valueOf(dev),20,BigDecimal.ONE);
    }
    private Evidence evidence(Scope scope, MindResearchOpportunity o, Feasibility state) {
        return new Evidence(scope,o,NOW.minusSeconds(1),NOW.plusSeconds(10),state);
    }
    @Test void feasibleFallbackPreservesIndependentResearchAndRejectsLowerRank() {
        var a=item(1,"STR-001",9,"a");
        var b=item(1,"STR-002",7,"a");
        var c=item(1,"STR-003",5,"a");
        var d=item(2,"STR-001",3,"a");
        var research=MindResearchOpportunityRanker.rank(NOW,List.of(d,c,b,a));
        var report=select(NOW,paper,research,List.of(evidence(paper,a,Feasibility.RISK_BLOCKED),
                evidence(paper,b,Feasibility.FEASIBLE),evidence(paper,c,Feasibility.FEASIBLE),
                evidence(paper,d,Feasibility.FEASIBLE)));
        assertEquals(List.of(b,d),report.candidates().stream().map(x->x.research().opportunity()).toList());
        assertEquals(List.of(1,2),report.candidates().stream().map(Candidate::feasibleRank).toList());
        assertEquals(List.of(2,4),report.candidates().stream().map(x->x.research().rank()).toList());
        assertEquals(List.of(Reason.RISK_BLOCKED,Reason.LOWER_RANK_SAME_INSTRUMENT),
                report.rejected().stream().map(Rejection::reason).toList());
        assertEquals(a,research.ranked().getFirst().opportunity());
        assertFalse(report.canAuthorizeCapital());
        assertFalse(report.orderDispatchAuthorized());
    }
    @Test void accountModeOwnerAndExactOpportunityCannotBeSubstituted() {
        var a=item(1,"STR-001",9,"a");
        var changed=item(1,"STR-001",8,"a");
        var research=MindResearchOpportunityRanker.rank(NOW,List.of(a));
        var report=select(NOW,paper,research,List.of(evidence(other,a,Feasibility.FEASIBLE),
                evidence(live,a,Feasibility.FEASIBLE),evidence(paper,changed,Feasibility.FEASIBLE),
                evidence(new Scope("owner","B",Mode.PAPER),a,Feasibility.FEASIBLE)));
        assertTrue(report.candidates().isEmpty());
        assertEquals(Reason.MISSING_FEASIBILITY,report.rejected().getFirst().reason());
    }
    @Test void duplicateStaleFutureAndExpiredEvidenceAbstain() {
        var a=item(1,"STR-001",9,"a");
        var b=item(2,"STR-001",8,"a");
        var c=item(3,"STR-001",7,"a");
        var research=MindResearchOpportunityRanker.rank(NOW,List.of(a,b,c));
        var e=evidence(paper,a,Feasibility.FEASIBLE);
        var report=select(NOW,paper,research,List.of(e,e,
                new Evidence(paper,b,NOW.minusSeconds(10),NOW,Feasibility.FEASIBLE),
                new Evidence(paper,c,NOW.plusSeconds(1),NOW.plusSeconds(10),Feasibility.FEASIBLE)));
        assertTrue(report.candidates().isEmpty());
        assertEquals(List.of(Reason.AMBIGUOUS_FEASIBILITY,Reason.STALE_OR_FUTURE_FEASIBILITY,
                Reason.STALE_OR_FUTURE_FEASIBILITY),report.rejected().stream().map(Rejection::reason).toList());
        var expired=select(NOW.plusSeconds(30),paper,research,List.of(e));
        assertTrue(expired.rejected().stream().allMatch(x->x.reason()==Reason.EXPIRED_OPPORTUNITY));
        assertThrows(IllegalArgumentException.class,()->select(NOW.minusSeconds(1),paper,research,List.of()));
    }
    @Test void incompatibleGroupsRemainSeparateAndNoTradeIsExplicit() {
        var a=item(1,"STR-001",9,"a");
        var b=item(2,"STR-001",8,"b");
        var research=MindResearchOpportunityRanker.rank(NOW,List.of(a,b));
        var report=select(NOW,paper,research,List.of(evidence(paper,a,Feasibility.FEASIBLE),
                evidence(paper,b,Feasibility.FEASIBLE)));
        assertEquals(List.of(1,1),report.candidates().stream().map(Candidate::feasibleRank).toList());
        assertEquals(2,report.candidates().stream().map(x->x.research().group()).distinct().count());
        var empty=select(NOW,paper,MindResearchOpportunityRanker.rank(NOW,List.of()),List.of());
        assertTrue(empty.candidates().isEmpty());
        assertFalse(empty.orderDispatchAuthorized());
    }
}
