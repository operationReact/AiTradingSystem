package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindAdaptiveReviewTest {
    private MindAdaptiveReview.Window window(long n,String bps){
        return new MindAdaptiveReview.Window(n,n/2,bps==null?null:new BigDecimal(bps));
    }
    @Test void sparseAndNegativeEvidenceNeverPromotes(){
        assertEquals("INSUFFICIENT_EVIDENCE",MindAdaptiveReview.compare(window(29,"10"),window(40,"20")).state());
        var review=MindAdaptiveReview.compare(window(30,"10"),window(30,"-2"));
        assertEquals("SUSPENSION_REVIEW_REQUIRED",review.state());
        assertEquals(new BigDecimal("-12"),review.meanChangeBps());
        assertFalse(review.promotionAuthorized());
        assertFalse(review.orderDispatchAuthorized());
        assertEquals("ABSTENTION_REVIEW_REQUIRED",MindAdaptiveReview.compare(window(30,"-1"),window(30,"0")).state());
        assertEquals("DETERIORATION_REVIEW",MindAdaptiveReview.compare(window(30,"10"),window(30,"2")).state());
        assertEquals("OBSERVE_ONLY",MindAdaptiveReview.compare(window(30,"10"),window(30,"20")).state());
    }
    @Test void incompleteCoverageAndDistinctCohortsAndVersionsCannotBePooled(){
        UUID cohort=UUID.randomUUID(),other=UUID.randomUUID();
        var baseline=new MindAdaptiveOutcomeService.ResearchWindow(cohort,"MA","1","P1","BASELINE",30,window(30,"10"));
        var incomplete=new MindAdaptiveOutcomeService.ResearchWindow(cohort,"MA","1","P1","RECENT",31,window(30,"-2"));
        assertEquals("INSUFFICIENT_EVIDENCE",MindAdaptiveOutcomeService.comparisons(List.of(baseline,incomplete)).getFirst().review().state());
        var different=new MindAdaptiveOutcomeService.ResearchWindow(other,"MA","1","P1","RECENT",30,window(30,"-2"));
        assertTrue(MindAdaptiveOutcomeService.comparisons(List.of(baseline,different)).stream()
            .allMatch(c->"INSUFFICIENT_EVIDENCE".equals(c.review().state())));
        var version=new MindAdaptiveOutcomeService.ResearchWindow(cohort,"MA","2","P1","RECENT",30,window(30,"-2"));
        assertTrue(MindAdaptiveOutcomeService.comparisons(List.of(baseline,version)).stream()
            .allMatch(c->"INSUFFICIENT_EVIDENCE".equals(c.review().state())));
        var matched=new MindAdaptiveOutcomeService.ResearchWindow(cohort,"MA","1","P1","RECENT",30,window(30,"-2"));
        assertEquals("SUSPENSION_REVIEW_REQUIRED",MindAdaptiveOutcomeService.comparisons(List.of(baseline,matched)).getFirst().review().state());
    }
}
