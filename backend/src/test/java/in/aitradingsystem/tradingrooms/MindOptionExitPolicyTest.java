package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MindOptionExitPolicyTest {
    private static final Instant NOW=Instant.parse("2026-12-18T06:00:00Z");
    private boolean adverse(String strategy,String entry,String reason,Instant bar){
        return MindOptionExitPolicy.adverse(strategy,entry,reason,bar,NOW.minusSeconds(1),NOW.minusSeconds(600),NOW);
    }
    @Test void directionalOppositionAndRangeBreakoutInvalidate(){
        assertThat(adverse("strategy.STR-181","TREND_UP","REGIME_NOT_MATCHED: TREND_DOWN",NOW.minusSeconds(10))).isTrue();
        assertThat(adverse("strategy.STR-182","TREND_DOWN","REGIME_NOT_MATCHED: TREND_UP",NOW.minusSeconds(10))).isTrue();
        assertThat(adverse("strategy.STR-196","RANGE","REGIME_NOT_MATCHED: EXPANSION",NOW.minusSeconds(10))).isTrue();
        assertThat(adverse("strategy.STR-181","TREND_UP","REGIME_NOT_MATCHED: RANGE",NOW.minusSeconds(10))).isFalse();
    }
    @Test void noExitOnStaleMissingOrUnrelatedEvidence(){
        assertThat(adverse("strategy.STR-181","TREND_UP","REGIME_NOT_MATCHED: TREND_DOWN",NOW.minusSeconds(301))).isFalse();
        assertThat(adverse("strategy.STR-181","TREND_UP","REGIME_NOT_MATCHED: TREND_DOWN",null)).isFalse();
        assertThat(adverse("strategy.STR-181","TREND_UP","OPTION_CHAIN_OR_GREEKS_UNAVAILABLE",NOW.minusSeconds(10))).isFalse();
        assertThat(adverse("strategy.STR-196","TREND_UP","REGIME_NOT_MATCHED: TREND_DOWN",NOW.minusSeconds(10))).isFalse();
    }
    @Test void reasonsDoNotChangeExistingPriceThresholds(){
        assertThat(MindOptionExitPolicy.priceReason(10000,-800)).isEqualTo("OPTIONS_STOP_LOSS");
        assertThat(MindOptionExitPolicy.priceReason(10000,1500)).isEqualTo("OPTIONS_PROFIT_TARGET");
        assertThat(MindOptionExitPolicy.priceReason(10000,1499)).isNull();
    }
}
