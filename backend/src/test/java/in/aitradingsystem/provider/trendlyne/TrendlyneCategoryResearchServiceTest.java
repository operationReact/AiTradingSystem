package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static in.aitradingsystem.provider.trendlyne.TrendlyneCategoryResearchService.Category.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendlyneCategoryResearchServiceTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String STOCK =
        "stockHeaders:\n  unique_name | type | name\n  get_full_name | string | Stock\n"
        + "  NSEcode | string | NSE Symbol\nstockData:\n  Sample Company, INFY\n";
    private static JsonNode envelope(String text) {
        var result=JSON.createObjectNode();
        result.putObject("structuredContent").put("result",text);
        result.putArray("content").addObject().put("type","text").put("text",text);
        result.put("isError",false);
        return result;
    }
    private static TrendlyneCategoryEvidence.Evidence extract(
            TrendlyneCategoryResearchService.Category category,String subject,String text) {
        return TrendlyneCategoryEvidence.extract(category,subject,
            TrendlyneAcceptanceEvidence.categoryPayload(envelope(text)));
    }

    @Test void extractsAllObservedReadOnlyCategoryShapes() throws Exception {
        assertEquals(1,extract(ENTITY_SEARCH,"INFY","status: success\ndata:\n"
            + "  name | nse_code | bse_code\n  Sample | INFY | 500209").tables().get("entities").size());
        assertEquals(1,extract(PARAMETER_SEARCH,"roe",
            "{\"status\":\"success\",\"data\":[{\"parameter\":\"roea\",\"helping_text\":\"ROE Annual %\"}]}")
            .tables().get("parameters").size());

        assertTrue(extract(OVERVIEW,"INFY",STOCK+"technicalData:\n  RSI | 40\n"
            +"fundamentalData:\n  ROE | 25\nforcasterData:\n  consensus: sample")
            .sections().containsKey("forcasterData"));
        assertTrue(extract(TECHNICAL,"INFY",STOCK+"technicals:\n  RSI | 40").sections().containsKey("technicals"));
        assertEquals(1,extract(NEWS,"INFY","newsList:\n  NSEcode | pubDate | title\n"
            +"  INFY | 2026-12-15 | Sample headline").tables().get("news").size());
        String eventStock=STOCK.substring(0,STOCK.indexOf("stockData:"))+
            "stockData:\n  get_full_name: Sample Company\n  NSEcode: INFY\n";
        assertTrue(extract(EVENTS,"INFY",eventStock+"dividend:\n  tableData:\n    []").sections().containsKey("dividend"));
        assertEquals(2,extract(SHAREHOLDING,"INFY",STOCK+"summaryData:\n"
            +"  [\"Type\",\"Holding\"], [\"FII\",12.3]").tables().get("summaryData").size());

        String transaction="isCurtail: True\ncurtailMsg: Showing you 200 results\n"+STOCK
            +"tableData:\n  [\"Sample\",\"Sell\",100], [\"Sample\",\"Purchase\",200]\n"
            +"tableHeaders:\n  name | type | unique_name\n  Entity | string | name";
        for(var category:List.of(INSIDER,BULK_BLOCK)) {
            var result=extract(category,"INFY",transaction);
            assertTrue(result.partial());
            assertEquals(2,result.tables().get("transactions").size());
        }
        String markdown=JSON.createObjectNode()
            .put("markdown_data",JSON.writeValueAsString("Sample document\nSample table")).toString();
        assertEquals("Sample document\nSample table",extract(DOCUMENTS,"Sample report",markdown)
            .sections().get("markdown_data"));
        assertTrue(extract(SEMANTIC_STOCKS,"Sample query",markdown).sections().containsKey("markdown_data"));
        var underlying=extract(INDEX_UNDERLYING,"NIFTY","underlyingData:\n  symbol: NIFTY\n  ltp: 25000.60\n"
            +"  updated: 2026-12-15T10:01:00+00:00\n  pcroi: 0.88\n  pcrvol: 0.92\n  ivix: 14.25");
        assertEquals(25000.60,underlying.tables().get("underlying").path("ltp").asDouble(),0.0001);
    }

    @Test void rejectsWrongStockUnknownShapesAndExplicitError() {
        assertThrows(IllegalStateException.class,()->extract(TECHNICAL,"TCS",STOCK+"technicals:\n  RSI | 40"));
        assertThrows(IllegalStateException.class,()->extract(NEWS,"INFY","newsList:\n  NSEcode | title\n  TCS | Sample"));
        assertThrows(IllegalStateException.class,()->extract(OVERVIEW,"INFY","unrelated: sample"));
        assertThrows(TrendlyneAcceptanceEvidence.PlanRestricted.class,()->extract(OVERVIEW,"INFY",
            "{\"status\":\"error\",\"message\":\"Not supported [code:1013]\"}"));
    }

    @Test void cachesSuccessfulAndPartialResponsesWithoutAdditionalQuotaCall() {
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(status("PRO",10,true));
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,
            envelope("newsList:\n  NSEcode | title\n  INFY | Sample")));
        var service=new TrendlyneCategoryResearchService(gateway);
        var first=service.research(NEWS,"INFY");
        assertEquals("CATEGORY_DATA_RECEIVED",first.state());
        assertFalse(first.cached());
        var repeat=service.research(NEWS,"INFY");
        assertTrue(repeat.cached());
        assertEquals(first.acquiredAt(),repeat.acquiredAt());
        verify(gateway,times(1)).execute(any());
    }

    @Test void proRestrictedAndUnverifiedCategoriesNeverReserveCalls() {
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(status("PRO",10,true));
        var service=new TrendlyneCategoryResearchService(gateway);
        for(var category:List.of(WEEKLY_OHLC,MONTHLY_OHLC,IPO,PORTFOLIO,WATCHLIST))
            assertEquals("PLAN_RESTRICTED",service.research(category,"INFY").state());
        when(gateway.status()).thenReturn(status("MAX",10,true));
        assertEquals("NOT_CERTIFIED",service.research(WEEKLY_OHLC,"INFY").state());
        when(gateway.status()).thenReturn(status("PRO",10,false));
        assertEquals("CONNECTIVITY_UNVERIFIED",service.research(NEWS,"INFY").state());
        when(gateway.status()).thenReturn(status("PRO",0,true));
        assertEquals("QUOTA_EXHAUSTED",service.research(NEWS,"INFY").state());
        verify(gateway,never()).execute(any());
    }

    @Test void explicitOwnerResearchAfterRestartUsesOneValidatedCallWithoutNumericProbe() {
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(status("PRO",10,false));
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,
            envelope("newsList:\n  NSEcode | title\n  INFY | Sample")));
        var service=new TrendlyneCategoryResearchService(gateway);
        assertEquals("CONNECTIVITY_UNVERIFIED",service.research(NEWS,"INFY").state());
        var first=service.researchForOwner(NEWS,"INFY");
        assertEquals("CATEGORY_DATA_RECEIVED",first.state());
        var cached=service.researchForOwner(NEWS,"INFY");
        assertTrue(cached.cached());
        assertEquals(first.acquiredAt(),cached.acquiredAt());
        assertEquals("CONNECTIVITY_UNVERIFIED",service.research(NEWS,"INFY").state());
        verify(gateway,times(1)).execute(any());
        verify(gateway,never()).verifyConnectivity();
        verify(gateway,never()).recordNormalizedBatchAcceptance();
    }

    @Test void explicitOwnerStillHonorsQuotaAndPlanRestrictions() {
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        var service=new TrendlyneCategoryResearchService(gateway);
        when(gateway.status()).thenReturn(status("PRO",0,false));
        assertEquals("QUOTA_EXHAUSTED",service.researchForOwner(NEWS,"INFY").state());
        assertEquals("PLAN_RESTRICTED",service.researchForOwner(WEEKLY_OHLC,"INFY").state());
        verify(gateway,never()).execute(any());
    }

    @Test void providerPlanErrorAndAmbiguousFailureAreNotImmediatelyRetried() {
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(status("PRO",10,true));
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,
            envelope("{\"status\":\"error\",\"message\":\"Not supported [code:1013]\"}")));
        var service=new TrendlyneCategoryResearchService(gateway);
        assertEquals("PLAN_RESTRICTED",service.research(NEWS,"INFY").state());
        assertTrue(service.research(NEWS,"INFY").cached());
        verify(gateway,times(1)).execute(any());
    }

    @Test void existingEntityCachePreviewDoesNotReserveAnotherCall(){
        var gateway=mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(status("PRO",10,true));
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,
            envelope("status: success\ndata:\n  name | nse_code | bse_code\n  Sample | INFY | 500209")));
        var service=new TrendlyneCategoryResearchService(gateway);
        assertTrue(service.cachedEntitySearches().isEmpty());
        var first=service.research(ENTITY_SEARCH,"INFY");
        assertEquals("CATEGORY_DATA_RECEIVED",first.state());
        var cached=service.cachedEntitySearches();
        assertEquals(1,cached.size());
        assertTrue(cached.getFirst().cached());
        assertEquals(first.acquiredAt(),cached.getFirst().acquiredAt());
        when(gateway.status()).thenReturn(status("PRO",10,false));
        assertTrue(service.cachedEntitySearches().isEmpty());
        verify(gateway,times(1)).execute(any());
    }

    private static TrendlynePersonalQuotaGateway.Status status(String plan,int remaining,boolean verified) {
        return new TrendlynePersonalQuotaGateway.Status(true,plan,60,1200,32,32,remaining,
            verified?"CONNECTIVITY_VERIFIED":"CONNECTIVITY_UNVERIFIED",verified,"MINTTICK_LOCAL_ROLLING");
    }
}
