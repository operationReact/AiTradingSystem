package in.aitradingsystem.scanner;

import in.aitradingsystem.instrument.Instrument;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class MindRosterPolicyTest {
    private MindRosterPolicy.Stock stock(int n,boolean liquid) {
        return new MindRosterPolicy.Stock(new Instrument(n,"NSE_CM","NSE",""+n,"STOCK"+n+"-EQ",
            "Stock "+n,"EQ",null,null,1,new BigDecimal("0.05"),UUID.randomUUID()),1,
            liquid?BigDecimal.valueOf(10000-n):null);
    }
    @Test void partitionsExpandedRosterWithoutOverlap() {
        var stocks=IntStream.rangeClosed(1,1500).mapToObj(i->stock(i,true)).toList();
        var plan=MindRosterPolicy.plan(stocks,1500);
        assertThat(plan.priority()).hasSize(250);
        assertThat(plan.active()).hasSize(500);
        assertThat(plan.discovery()).hasSize(750);
        assertThat(plan.all()).hasSize(1500);
        assertThat(plan.priority()).doesNotContainAnyElementsOf(plan.active());
        assertThat(plan.discovery()).doesNotContainAnyElementsOf(plan.active());
    }
    @Test void excludesMissingLiquidityFromFastTiersAndDeduplicates() {
        var plan=MindRosterPolicy.plan(List.of(stock(1,true),stock(1,true),stock(2,false)),1000);
        assertThat(plan.all()).hasSize(2);
        assertThat(plan.priority()).hasSize(1);
        assertThat(plan.active()).isEmpty();
        assertThat(plan.discovery()).hasSize(1);
    }
    @Test void limitsAreExplicit() {
        MindRosterPolicy.validateLimits(1000,250,0,100);
        MindRosterPolicy.validateLimits(1500,500,250,50);
        assertThatThrownBy(()->MindRosterPolicy.validateLimits(1501,500,250,100)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->MindRosterPolicy.validateLimits(1500,501,250,100)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->MindRosterPolicy.validateLimits(1500,500,250,101)).isInstanceOf(IllegalStateException.class);
    }
}
