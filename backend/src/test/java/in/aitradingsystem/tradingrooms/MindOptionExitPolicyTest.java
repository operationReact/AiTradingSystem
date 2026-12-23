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
    @Test void tradingCostAloneNeverStopsABasketButAMarketMoveDoes(){
        var range=MindOptionExitPolicy.RANGE;
        // Real 23 Dec Nifty butterfly shape: 186223 paise at risk, about 19000 paise of spread and charges.
        assertThat(MindOptionExitPolicy.priceReason(range,186223,-19000)).isEqualTo("OPTIONS_STOP_LOSS");
        assertThat(MindOptionExitPolicy.priceReason(range,186223,-19000,19000)).isNull();
        assertThat(MindOptionExitPolicy.priceReason(range,186223,-19000-13036,19000)).isEqualTo("OPTIONS_STOP_LOSS");
        // Profit is still counted only after every cost.
        assertThat(MindOptionExitPolicy.priceReason(range,186223,18000,19000)).isNull();
        assertThat(MindOptionExitPolicy.priceReason(range,186223,18623,19000)).isEqualTo("OPTIONS_PROFIT_TARGET");
    }
    @Test void priceExitMustLastAcrossSeveralChecks(){
        assertThat(MindOptionExitPolicy.priceExitConfirmed(NOW,NOW)).isFalse();
        assertThat(MindOptionExitPolicy.priceExitConfirmed(NOW.minusSeconds(5),NOW)).isFalse();
        assertThat(MindOptionExitPolicy.priceExitConfirmed(NOW.minusSeconds(6),NOW)).isTrue();
        assertThat(MindOptionExitPolicy.priceExitConfirmed(null,NOW)).isFalse();
    }
    @Test void boughtOptionKeepsItsWiderStopIntradayOnly(){
        var bought=MindOptionExitPolicy.choose("strategy.STR-181","TREND_UP",true);
        assertThat(bought).isEqualTo(MindOptionExitPolicy.LONG_PREMIUM);
        assertThat(MindOptionExitPolicy.restore(bought.snapshot())).isEqualTo(bought);
        assertThat(MindOptionExitPolicy.choose("strategy.STR-181","TREND_UP",false)).isEqualTo(MindOptionExitPolicy.DIRECTIONAL);
        assertThat(MindOptionExitPolicy.choose("strategy.STR-183","TREND_UP",true)).isEqualTo(MindOptionExitPolicy.DIRECTIONAL);
        assertThat(MindOptionExitPolicy.priceReason(bought,1_100_000,-274_999,0)).isNull();
        assertThat(MindOptionExitPolicy.priceReason(bought,1_100_000,-275_000,0)).isEqualTo("OPTIONS_STOP_LOSS");
        assertThat(MindOptionExitPolicy.priceReason(bought,1_100_000,900_000,0)).isNull();
        assertThat(bought.trailing(1_100_000,900_000,100_000)).isFalse();
    }
    @Test void basketsWhoseCostsSwallowTheirRiskAreSkipped(){
        assertThat(MindOptionExitPolicy.affordable(27627,9752)).isFalse();
        assertThat(MindOptionExitPolicy.affordable(186223,19000)).isTrue();
        assertThat(MindOptionExitPolicy.affordable(10000,1500)).isTrue();
        assertThat(MindOptionExitPolicy.affordable(10000,1501)).isFalse();
        assertThat(MindOptionExitPolicy.affordable(0,0)).isFalse();
    }
    @Test void reasonsDoNotChangeExistingPriceThresholds(){
        assertThat(MindOptionExitPolicy.priceReason(10000,-800)).isEqualTo("OPTIONS_STOP_LOSS");
        assertThat(MindOptionExitPolicy.priceReason(10000,1500)).isEqualTo("OPTIONS_PROFIT_TARGET");
        assertThat(MindOptionExitPolicy.priceReason(10000,1499)).isNull();
    }
}
