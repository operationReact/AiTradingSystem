package in.aitradingsystem.tradingrooms;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MindOptionMarginServiceTest {
    private final Instant now=Instant.parse("2026-12-18T05:30:00Z");
    private final UUID owner=UUID.randomUUID();
    private final CustomerUpstoxOAuthService upstox=mock(CustomerUpstoxOAuthService.class);
    private final List<FnoBasketPayoff.Leg> legs=List.of(
        new FnoBasketPayoff.Leg("NSE_FO|1","CE",BigDecimal.valueOf(25000),-65,BigDecimal.TEN,BigDecimal.valueOf(11)),
        new FnoBasketPayoff.Leg("NSE_FO|2","PE",BigDecimal.valueOf(25000),-65,BigDecimal.TEN,BigDecimal.valueOf(11)));
    @Test void brokerBasketEstimateCannotBeReplacedWithExpiryRisk(){
        var data=new ObjectMapper().createObjectNode().put("required_margin",150000).put("final_margin",120000);
        when(upstox.optionBasketMargin(eq(owner),anyList())).thenReturn(new CustomerUpstoxOAuthService.AccountData("UPSTOX",now,data));
        var estimate=new MindOptionMarginService(upstox,Clock.fixed(now,ZoneOffset.UTC),true).estimate(owner,"SWING",legs).orElseThrow();
        assertEquals(15000000,estimate.requiredPaise());
        assertTrue(estimate.reservePaise()>18750000);
        verify(upstox).optionBasketMargin(eq(owner),argThat(i->i.size()==2&&i.stream().allMatch(l->"D".equals(l.product())&&"SELL".equals(l.transactionType())&&l.quantity()==65)));
        assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(legs));
    }
    @Test void unavailableOrStaleMarginNeverCreatesAnEstimate(){
        var data=new ObjectMapper().createObjectNode().put("required_margin",150000);
        when(upstox.optionBasketMargin(eq(owner),anyList())).thenReturn(new CustomerUpstoxOAuthService.AccountData("UPSTOX",now.minusSeconds(31),data));
        assertTrue(new MindOptionMarginService(upstox,Clock.fixed(now,ZoneOffset.UTC),true).estimate(owner,"INTRADAY",legs).isEmpty());
        assertTrue(new MindOptionMarginService(upstox,Clock.fixed(now,ZoneOffset.UTC),false).estimate(owner,"INTRADAY",legs).isEmpty());
    }
}
