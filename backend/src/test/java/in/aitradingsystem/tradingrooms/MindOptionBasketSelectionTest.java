package in.aitradingsystem.tradingrooms;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionBasketSelectionTest {
    @Test void eachEligibleStrategyCanBeSelectedInTheSameSignalWindow(){
        Instant bar=Instant.ofEpochSecond(0);
        var candidates=List.of("a","b","c","d").stream()
            .map(id->new MindOptionBasketService.Signal(id,bar,BigDecimal.TEN)).toList();
        var used=new HashSet<String>();
        for(int i=0;i<4;i++){
            var next=MindOptionBasketService.nextCandidate(candidates,used,bar.plusSeconds(20L*i));
            assertNotNull(next);
            assertTrue(used.add(next.strategy()));
        }
        assertNull(MindOptionBasketService.nextCandidate(candidates,used,bar.plusSeconds(80)));
        assertNotEquals(MindOptionBasketService.nextCandidate(candidates,Set.of(),bar),
            MindOptionBasketService.nextCandidate(candidates,Set.of(),bar.plusSeconds(20)));
    }
    @Test void sharedRiskBudgetAccountsForEveryStillOpenBasket(){
        var wallet=new MindOptionBasketService.Wallet(1000000,900000,false,"INTRADAY");
        assertEquals(100000,MindOptionBasketService.riskBudget(wallet,0));
        assertEquals(20000,MindOptionBasketService.riskBudget(wallet,480000));
        assertEquals(0,MindOptionBasketService.riskBudget(wallet,500000));
        assertEquals(5000,MindOptionBasketService.riskBudget(new MindOptionBasketService.Wallet(1000000,5000,false,"SWING"),0));
    }
    @Test void managedSimulationHasNoFixedCashBudget(){
        var managed=new MindOptionBasketService.Wallet(1000000,0,false,"SWING",0,true);
        assertEquals(Long.MAX_VALUE,MindOptionBasketService.riskBudget(managed,999999999));
        assertEquals(0,MindOptionBasketService.riskBudget(new MindOptionBasketService.Wallet(1000000,0,false,"SWING"),0));
    }
}
