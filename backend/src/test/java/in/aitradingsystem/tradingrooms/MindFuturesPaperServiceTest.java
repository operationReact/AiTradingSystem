package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Clock;
import org.junit.jupiter.api.Test;

class MindFuturesPaperServiceTest {
    @Test void missingOwnerCannotSelectAnyAutomaticFuturesRoom() {
        var service=new MindFuturesPaperService(null,null,null,null,Clock.systemUTC(),"",true);
        assertThat(service.rooms()).isEmpty();
    }
    @Test void onlyVerifiedUpwardMomentumCanTriggerLongPaperEntry() {
        var upward=new FnoFuturesResearchService.StrategyStatus(
            FnoFuturesMomentumV1.STRATEGY_ID,"RESEARCH_CANDIDATE",
            "FUT_MOM_UPWARD_BREAKOUT_OBSERVED",Instant.EPOCH,"UPSTOX",1,1,7,"RESEARCH_ONLY");
        var downward=new FnoFuturesResearchService.StrategyStatus(
            FnoFuturesMomentumV1.STRATEGY_ID,"RESEARCH_CANDIDATE",
            "FUT_MOM_DOWNWARD_BREAKOUT_OBSERVED",Instant.EPOCH,"UPSTOX",1,1,7,"RESEARCH_ONLY");
        assertThat(MindFuturesPaperService.upwardCandidate(upward)).isTrue();
        assertThat(MindFuturesPaperService.upwardCandidate(downward)).isFalse();
        assertThat(MindFuturesPaperService.upwardCandidate(null)).isFalse();
    }

    @Test void paperMarginAndFeesUseExactPaise() {
        var price=new BigDecimal("25000.00");
        assertThat(MindFuturesPaperService.margin(price,65)).isEqualTo(40_625_000L);
        assertThat(MindFuturesPaperService.fee(price,65)).isEqualTo(162_500L);
    }
}
