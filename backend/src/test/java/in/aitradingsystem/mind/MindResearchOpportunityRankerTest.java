package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.mind.MindResearchOpportunity.*;
import static in.aitradingsystem.mind.MindResearchOpportunityRanker.Reason.*;

class MindResearchOpportunityRankerTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private MindResearchOpportunity candidate(long id,String strategy,Direction direction,Product product,Horizon horizon,
            String cohort,long dev,long holdout,Instant expiry){
        return new MindResearchOpportunity(product,horizon,direction,id,"TEST"+id,strategy,NOW.minusSeconds(1),expiry,
                "UP_NORMAL","regime-v1",cohort,"a".repeat(40),NOW.minusSeconds(100),1,40,
                BigDecimal.valueOf(dev),20,BigDecimal.valueOf(holdout));
    }
    @Test void developmentRankIsIndependentOfHoldoutAndInputOrder(){
        var a=candidate(1,"STR-001",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",8,1,NOW.plusSeconds(30));
        var b=candidate(2,"STR-002",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",4,20,NOW.plusSeconds(30));
        var report=MindResearchOpportunityRanker.rank(NOW,List.of(b,a));
        assertEquals(List.of(a,b),report.ranked().stream().map(MindResearchOpportunityRanker.Ranked::opportunity).toList());
        assertEquals(List.of(1,2),report.ranked().stream().map(MindResearchOpportunityRanker.Ranked::rank).toList());
        assertEquals(report,MindResearchOpportunityRanker.rank(NOW,List.of(a,b)));
        assertFalse(report.canAuthorizeCapital());
        assertFalse(report.orderDispatchAuthorized());
    }
    @Test void productsHorizonsAndCostCohortsAreNotCompared(){
        var a=candidate(1,"STR-001",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",8,1,NOW.plusSeconds(30));
        var b=candidate(2,"STR-002",Direction.LONG,Product.EQUITY,Horizon.SWING,"cost-a",4,20,NOW.plusSeconds(30));
        var c=candidate(3,"STR-003",Direction.LONG,Product.ETF,Horizon.INTRADAY,"cost-a",4,20,NOW.plusSeconds(30));
        var d=candidate(4,"STR-004",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-b",4,20,NOW.plusSeconds(30));
        var report=MindResearchOpportunityRanker.rank(NOW,List.of(a,b,c,d));
        assertEquals(4,report.ranked().size());
        assertTrue(report.ranked().stream().allMatch(x->x.rank()==1));
        assertEquals(4,report.ranked().stream().map(MindResearchOpportunityRanker.Ranked::group).distinct().count());
    }
    @Test void conflictingDirectionsDuplicatesAndExpiredEvidenceAbstain(){
        var a=candidate(1,"STR-001",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",8,1,NOW.plusSeconds(30));
        var b=candidate(1,"STR-002",Direction.SHORT,Product.EQUITY,Horizon.INTRADAY,"cost-b",4,20,NOW.plusSeconds(30));
        var c=candidate(2,"STR-003",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",4,20,NOW.plusSeconds(30));
        var d=candidate(3,"STR-004",Direction.LONG,Product.EQUITY,Horizon.INTRADAY,"cost-a",4,20,NOW);
        var report=MindResearchOpportunityRanker.rank(NOW,List.of(a,b,c,c,d));
        assertTrue(report.ranked().isEmpty());
        assertEquals(2,report.rejected().stream().filter(x->x.reason()==CONFLICTING_DIRECTIONS).count());
        assertEquals(2,report.rejected().stream().filter(x->x.reason()==DUPLICATE_EVIDENCE).count());
        assertEquals(1,report.rejected().stream().filter(x->x.reason()==EXPIRED_OR_FUTURE).count());
    }
}
