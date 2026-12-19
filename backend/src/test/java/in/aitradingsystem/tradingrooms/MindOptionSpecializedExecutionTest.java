package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MindOptionSpecializedExecutionTest {
    private static final Instant NOW=Instant.parse("2026-12-18T05:00:00Z");
    private static FnoIvRankResearchService.IvContext context(String reason,int rank,Instant at,int sessions){
        return new FnoIvRankResearchService.IvContext(at,BigDecimal.valueOf(20),BigDecimal.valueOf(rank),BigDecimal.valueOf(rank),sessions,reason);
    }
    @Test void onlyVerifiedFreshReversalWithEnoughHistoryEnablesIvExecution(){
        String high="IV_RANK_HIGH_IV_PULLBACK_RESEARCH_ONLY",low="IV_RANK_LOW_IV_REBOUND_RESEARCH_ONLY";
        assertThat(MindOptionIvRankExecution.regime(context(high,85,NOW.minusSeconds(5),200),NOW)).isEqualTo(MindOptionIvRankExecution.HIGH);
        assertThat(MindOptionIvRankExecution.regime(context(low,15,NOW.minusSeconds(5),200),NOW)).isEqualTo(MindOptionIvRankExecution.LOW);
        assertThat(MindOptionIvRankExecution.regime(context(high,85,NOW.minusSeconds(181),200),NOW)).isNull();
        assertThat(MindOptionIvRankExecution.regime(context(high,85,NOW,199),NOW)).isNull();
        assertThat(MindOptionIvRankExecution.regime(context("IV_RANK_NO_VERIFIED_REVERSAL",85,NOW,200),NOW)).isNull();
        assertThat(MindOptionIvRankExecution.regime(context(high,15,NOW,200),NOW)).isNull();
    }
    @Test void priorityRequiresAgreementAndSampleAndIsBounded(){
        assertThat(bonus(29,15,.10,.10)).isZero();
        assertThat(bonus(30,14,.10,.10)).isZero();
        assertThat(bonus(30,15,.10,-.10)).isZero();
        assertThat(bonus(30,15,.001,.10)).isZero();
        assertThat(bonus(30,15,.20,.04)).isEqualTo(4);
        assertThat(bonus(30,15,-.20,-.04)).isEqualTo(-4);
        assertThat(bonus(30,15,.50,.50)).isEqualTo(10);
    }
    private static int bonus(int t,int v,double train,double validation){
        return MindOptionForwardLearning.priorityAdjustment(new MindOptionForwardLearning.Evidence("s","r","p",t,v,0,train,validation,"REVIEW_ONLY"));
    }
}
