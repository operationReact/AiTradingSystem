package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.UpstoxFnoInstrumentUniverse;
import in.aitradingsystem.provider.upstox.UpstoxFnoV3LiveFeedService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionStreamingCoverageTest {
    private static final LocalDate EXPIRY=LocalDate.of(2026,12,29);
    private static final Instant NOW=Instant.parse("2026-12-22T05:00:00Z");
    private static final BigDecimal ONE=BigDecimal.ONE;
    private static UpstoxFnoInstrumentUniverse.Contract contract(String key,String type){
        return new UpstoxFnoInstrumentUniverse.Contract(key,"NSE_INDEX|Nifty Bank","x","x",type,EXPIRY,ONE,65,ONE,null,true);
    }
    private static UpstoxFnoV3LiveFeedService.DisplayQuote quote(String key,BigDecimal iv){
        return new UpstoxFnoV3LiveFeedService.DisplayQuote(key,ONE,ONE,1L,iv,ONE,ONE,ONE,ONE,ONE,ONE,NOW,NOW);
    }
    @Test void selectsOnlyVerifiedListedOptionExpiriesWithObservedQuoteFields(){
        var rows=Map.of("NSE_FO|1",contract("NSE_FO|1","CE"),"NSE_FO|2",contract("NSE_FO|2","PE"),"NSE_FO|3",contract("NSE_FO|3","FUT"));
        var invalid=List.of(quote("NSE_FO|2",null),quote("NSE_FO|3",ONE),quote("NSE_FO|unknown",ONE));
        assertTrue(CustomerFnoDiscoveryController.researchQuoteCoverage(rows,invalid).isEmpty());
        var mixed=new ArrayList<>(invalid);mixed.add(quote("NSE_FO|1",ONE));
        assertEquals(Map.of("NSE_INDEX|Nifty Bank",List.of(EXPIRY)),CustomerFnoDiscoveryController.researchQuoteCoverage(rows,mixed));
    }
}
