package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneToolRequestTest {
    @Test void stockValuesUseDocumentedWireArgumentsAndDeduplicate() {
        var req = TrendlyneToolRequest.stockValues(List.of("INFY","INFY","RELIANCE"), List.of("roea","pettm"));
        assertEquals("get_stock_parameter_values",req.name());
        assertEquals(2,req.arguments().path("stock_codes").size());
        assertEquals("roea",req.arguments().path("parameters").get(0).asText());
        req.arguments().removeAll();
        assertTrue(req.arguments().has("stock_codes"));
    }
    @Test void enforcesBothBatchDimensions() {
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(
            IntStream.range(0,11).mapToObj(i->"S"+i).toList(),List.of("p")));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(
            List.of("INFY"),IntStream.range(0,51).mapToObj(i->"p"+i).toList()));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.stockValues(List.of(),List.of("p")));
    }
    @Test void discoveryToolsHaveDocumentedNames() {
        assertEquals("search_entities",TrendlyneToolRequest.searchEntities("Infosys").name());
        assertEquals("search_financial_parameters",TrendlyneToolRequest.searchParameters("ROE").name());
    }
    @Test void constructsSingleReadOnlyRpc() {
        var rpc = new TrendlyneMcpDiscovery().toolCall(TrendlyneToolRequest.searchParameters("ROE"),12);
        assertEquals("tools/call",rpc.path("method").asText());
        assertEquals(12,rpc.path("id").asInt());
        assertEquals("ROE",rpc.path("params").path("arguments").path("query").asText());
    }
    @Test void exhaustedBudgetFailsBeforeNetworkAccess() {
        var ex = assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            new TrendlyneMcpDiscovery().call("invalid", TrendlyneToolRequest.searchParameters("ROE"),
                new TrendlyneRequestPlanner.Budget(0,0,0)));
        assertEquals(TrendlyneMcpDiscovery.Failure.BUDGET_EXHAUSTED,ex.reason());
    }
    @Test void providerErrorAndMalformedResultFailClosed() throws Exception {
        var client = new TrendlyneMcpDiscovery();
        var mapper = new ObjectMapper();
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            client.checkedToolResult(mapper.readTree("{\"isError\":true,\"content\":[]}")));
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class, () ->
            client.checkedToolResult(mapper.readTree("{}")));
        assertTrue(client.checkedToolResult(mapper.readTree("{\"content\":[{\"type\":\"text\",\"text\":\"synthetic\"}]}")).has("content"));
    }

    @Test void checksDiscoveredSchemaBeforeInvokingTool() throws Exception {
        var mapper = new ObjectMapper();
        var client = new TrendlyneMcpDiscovery();
        var request = TrendlyneToolRequest.stockValues(List.of("INFY"),List.of("roea"));
        var schema = mapper.readTree("""
            {"type":"object","properties":{
                "stock_codes":{"type":"array","items":{"type":"string"},"maxItems":10},
                "parameters":{"type":"array","items":{"type":"string"},"maxItems":50}
            },"required":["stock_codes","parameters"]}
            """);
        assertDoesNotThrow(() -> client.verifyToolSchema(request,schema));
        var changed = schema.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)changed.path("properties").path("stock_codes"))
            .put("type","string");
        assertEquals(TrendlyneMcpDiscovery.Failure.TOOL_SCHEMA_MISMATCH,
            assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
                () -> client.verifyToolSchema(request,changed)).reason());
    }
    @Test void refusesMissingRequiredArgumentAndUnknownSchema() throws Exception {
        var mapper = new ObjectMapper();
        var client = new TrendlyneMcpDiscovery();
        var request = TrendlyneToolRequest.searchParameters("ROE");
        var schema = mapper.readTree("""
            {"type":"object","properties":{"query":{"type":"string"},"new_required":{"type":"string"}},
             "required":["query","new_required"]}
            """);
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
            () -> client.verifyToolSchema(request,schema));
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
            () -> client.verifyToolSchema(request,null));
    }

    @Test void supportsOwnershipInsiderAndBlockDealViews() {
        var req = TrendlyneToolRequest.ownership("INFY", TrendlyneToolRequest.OwnershipView.SHAREHOLDING);
        assertEquals("get_ownership_deals_insider_sast",req.name());
        assertEquals("INFY",req.arguments().path("stock_code").asText());
        assertEquals("shareholding",req.arguments().path("type").asText());
        assertEquals("sast",TrendlyneToolRequest.ownership("INFY",
            TrendlyneToolRequest.OwnershipView.SAST).arguments().path("type").asText());
        assertEquals("bulblockdeal",TrendlyneToolRequest.ownership("INFY",
            TrendlyneToolRequest.OwnershipView.BULBLOCKDEAL).arguments().path("type").asText());
    }
    @Test void supportsAllDocumentedOverviewViews() {
        for (var view : TrendlyneToolRequest.OverviewView.values()) {
            var req = TrendlyneToolRequest.overview("RELIANCE",view);
            assertEquals("get_overview_news_corp_events",req.name());
            assertEquals(view.name().toLowerCase(java.util.Locale.ROOT),req.arguments().path("type").asText());
        }
    }
    @Test void supportsDocumentAndRecentEodResearch() {
        var docs = TrendlyneToolRequest.documents("Infosys annual report operating margin");
        assertEquals("get_document_search_results",docs.name());
        assertEquals("Infosys annual report operating margin",docs.arguments().path("query").asText());
        var bars = TrendlyneToolRequest.eod("INFY",TrendlyneToolRequest.EodPeriod.MONTHLY);
        assertEquals("get_stock_eod_ohlc",bars.name());
        assertEquals("monthly",bars.arguments().path("period").asText());
        assertEquals("weekly",TrendlyneToolRequest.eod("INFY",TrendlyneToolRequest.EodPeriod.WEEKLY)
            .arguments().path("period").asText());
    }
    @Test void rejectsMissingViewAndInvalidStockCode() {
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.eod("INFY",null));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.overview("bad code",
            TrendlyneToolRequest.OverviewView.NEWS));
        assertThrows(IllegalArgumentException.class, () -> TrendlyneToolRequest.documents(" "));
    }
}
