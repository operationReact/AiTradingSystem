package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MindOptionForwardPlanTest {
    static final Instant NOW=Instant.parse("2026-12-18T04:00:00Z");
    static final LocalDate EXPIRY=LocalDate.of(2026,12,22);
    static final BigDecimal STRIKE=new BigDecimal("25000");
    static CustomerPaperFnoMarketController.Market market(String key,String price){
        var leg=new CustomerPaperFnoMarketController.Leg(key,"NIFTY CALL","CE",65,new BigDecimal("0.05"),
            new BigDecimal("99"),new BigDecimal(price),NOW,NOW,true,true,
            null,null,null,null,null,null,null,null);
        return new CustomerPaperFnoMarketController.Market("NSE_INDEX|Nifty 50",EXPIRY,"UPSTOX",
            "FRESH_QUOTES",NOW,true,true,false,false,List.of(new CustomerPaperFnoMarketController.Strike(STRIKE,leg,null)),STRIKE,Map.of());
    }
    static final String PLAN="""
        {"anchor":25000,"legs":[{"instrumentKey":"NSE_FO|12345","optionType":"CE","side":"BUY",
        "lots":1,"lotSize":65,"strike":25000,"expiry":"2026-12-22","bid":99,"ask":100}]}
        """;
    @Test void exactContractWithFreshPriceAcceptedButSubstituteAndChasedPriceRejected(){
        var plan=MindOptionForwardPlan.parse(PLAN);
        assertThat(MindOptionForwardPlan.exactParts(plan,market("NSE_FO|12345","104"),null))
            .singleElement().satisfies(p->{assertThat(p.leg().instrumentKey()).isEqualTo("NSE_FO|12345");assertThat(p.lots()).isEqualTo(1);});
        assertThat(MindOptionForwardPlan.exactParts(plan,market("NSE_FO|67890","100"),null)).isEmpty();
        assertThat(MindOptionForwardPlan.exactParts(plan,market("NSE_FO|12345","106"),null)).isEmpty();
        assertThat(MindOptionForwardPlan.exactParts(MindOptionForwardPlan.parse(PLAN.replace("65","50")),market("NSE_FO|12345","100"),null)).isEmpty();
    }
    @Test void expiredOrFutureObservationCannotBeExecuted(){
        assertThat(MindOptionForwardPlan.fresh(NOW.minusSeconds(10),NOW.minusSeconds(60),NOW)).isTrue();
        assertThat(MindOptionForwardPlan.fresh(NOW.minusSeconds(90),NOW.minusSeconds(100),NOW)).isFalse();
        assertThat(MindOptionForwardPlan.fresh(NOW.plusSeconds(1),NOW,NOW)).isFalse();
        assertThat(MindOptionForwardPlan.fresh(NOW.minusSeconds(1),NOW.minusSeconds(300),NOW)).isFalse();
    }
}
