package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.scanner.MindEnrichmentPriority;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Offline contract reproduction: synthetic fixtures only. No credentials, HTTP calls,
 * provider quota, databases, deployment, or real trade execution. */
class TrendlyneOfflineContractReproductionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TrendlyneRequestPlanner.Batch BATCH =
        new TrendlyneRequestPlanner.Batch(List.of("INFY"),List.of("roea"));
    private static final String MARKDOWN = "| NSE Code | ROE Annual % |\n|---|---|\n| INFY | 25.4% |";
    private static final TrendlyneToolRequest REQUEST =
        TrendlyneToolRequest.stockValues(List.of("INFY"),List.of("roea"));

    @Test void structuredControlWorksInBothAcceptanceAndResearch() throws Exception {
        var envelope = JSON.readTree("{\"structuredContent\":{\"data\":[{\"nse_code\":\"INFY\",\"roea\":25.4}]}}");
        var payload = TrendlyneAcceptanceEvidence.payload(envelope);
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload));
        assertEquals(1,TrendlyneNumericBatch.normalize(payload,BATCH).size());
    }

    @Test void markdownAcceptedByConnectivityMustAlsoReachMindResearch() {
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",MARKDOWN);
        var payload = TrendlyneAcceptanceEvidence.payload(envelope);
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload));
        assertEquals(1,TrendlyneNumericBatch.normalize(payload,BATCH).size(),
            "Markdown accepted by connectivity must produce a numeric research observation");
    }

    @Test void exactSimpleArraySchemaIsAccepted() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","required":["stock_codes","parameters"],"properties":{
              "stock_codes":{"type":"array","items":{"type":"string"}},
              "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertDoesNotThrow(() -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema));
    }

    @Test void equivalentNullableArraySchemaShouldAcceptValidArrayArguments() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","required":["stock_codes","parameters"],"properties":{
              "stock_codes":{"anyOf":[{"type":"array","items":{"type":"string"}},{"type":"null"}]},
              "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertDoesNotThrow(() -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema),
            "A valid array must be recognized when explicitly permitted by anyOf");
    }

    @Test void incompatibleSchemaMustStillBeRejected() throws Exception {
        var schema = JSON.readTree("""
            {"type":"object","properties":{"stock_codes":{"type":"string"},
                "parameters":{"type":"array","items":{"type":"string"}}}}
            """);
        assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
            () -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema));
    }

    @Test void markdownEndToEndResearchMustYieldObservationAndReuse() {
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        when(gateway.status()).thenReturn(new TrendlynePersonalQuotaGateway.Status(
            true,"PRO",60,1200,2,2,58,"CONNECTIVITY_VERIFIED",true,"MINTTICK_LOCAL_ROLLING"));
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",MARKDOWN);
        when(gateway.execute(any())).thenReturn(new TrendlynePersonalQuotaGateway.Outcome(
            TrendlynePersonalQuotaGateway.State.RECEIVED,envelope));
        var now = Instant.parse("2026-12-15T10:00:00Z");
        var snapshot = new MindEnrichmentPriority.Snapshot(now,now,1,1,0,1,0,
            List.of(new MindEnrichmentPriority.Candidate(1L,"INFY",4)));
        var service = new TrendlyneMindResearchService(gateway);
        var result = service.research(snapshot,Map.of(1L,"INFY"),List.of("roea"));
        assertEquals("NORMALIZED",result.state(),"A valid Markdown response must not be discarded");
        assertEquals(1,result.observations().size());
        assertEquals("REUSED",service.research(snapshot,Map.of(1L,"INFY"),List.of("roea")).state());
        verify(gateway,times(1)).execute(any());
    }

    @Test void providerErrorMustNeverBecomeFinancialData() throws Exception {
        var envelope = JSON.readTree("""
            {"isError":true,"structuredContent":{"data":[{"nse_code":"INFY","roea":25.4}]}}
            """);
        assertThrows(IllegalStateException.class,() -> TrendlyneAcceptanceEvidence.payload(envelope));
    }

    @Test void composedSchemaPreservesSiblingAndBranchConstraints() throws Exception {
        for (String property : List.of(
            "{\"anyOf\":[{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":2},{\"type\":\"null\"}]}",
            "{\"anyOf\":[{\"type\":\"array\",\"items\":{\"type\":\"string\"}},{\"type\":\"null\"}],\"maxItems\":0}",
            "{\"oneOf\":[{\"type\":\"array\",\"items\":{\"type\":\"string\"}},{\"type\":\"array\",\"items\":{\"type\":\"string\"}}]}",
            "{\"anyOf\":[{\"type\":\"array\",\"items\":{\"type\":\"integer\"}},{\"type\":\"null\"}]}",
            "{\"type\":\"array\",\"items\":{\"type\":\"string\",\"pattern\":\"^TCS$\"}}")) {
            var schema = JSON.readTree("{\"type\":\"object\",\"properties\":{\"stock_codes\":"
                + property + ",\"parameters\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}}");
            assertThrows(TrendlyneMcpDiscovery.DiscoveryException.class,
                () -> new TrendlyneMcpDiscovery().verifyToolSchema(REQUEST,schema));
        }
    }

    @Test void generalMarkdownBatchNormalizesOnlyExactRequestedStocksAndMetrics() {
        var batch = new TrendlyneRequestPlanner.Batch(List.of("TCS","INFY"),List.of("roea","pettm"));
        var table = "| stock_code | ROE Annual % | pettm | other |\n|---|---|---|---|\n"
            + "| INFY | 25.4% | 30 | 999 |\n| TCS | 20 | 25 | 999 |\n| OTHER | 99 | 99 | 999 |";
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",table);
        var values = TrendlyneNumericBatch.normalize(TrendlyneAcceptanceEvidence.payload(envelope),batch);
        assertEquals(4,values.size());
        assertEquals("TCS",values.get(0).stockCode());
        assertEquals("INFY",values.get(2).stockCode());
        assertEquals(new java.math.BigDecimal("25.4"),values.get(2).value());
        assertTrue(values.stream().noneMatch(v->"other".equals(v.parameter()) || "OTHER".equals(v.stockCode())));
    }

    @Test void duplicateStocksHeadersAndUnidentifiedUnitsFailClosed() {
        for (String table : List.of(
            MARKDOWN + "\n| INFY | 26.0% |",
            "| Symbol | roea | ROE Annual % |\n|---|---|---|\n| INFY | 25 | 26 |",
            "| Symbol | ROE quarterly |\n|---|---|\n| INFY | 25 |",
            "| Symbol | roea |\n|---|---|\n| INFY | 25x |",
            "| Symbol | roea |\n|---|---|\n| TCS | 25 |",
            "| Symbol | roea |\n|---|---|\n| INFY | 25 |\n\n| Symbol | roea |\n|---|---|\n| INFY | 26 |",
            "| Symbol | roea |\n| INFY | 25 |")) {
            var payload = JSON.getNodeFactory().textNode(table);
            assertTrue(TrendlyneNumericBatch.normalize(payload,BATCH).isEmpty(),table);
            assertFalse(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload),table);
        }
    }

    @Test void acceptsMaximumDocumentedBatchWithoutAnyProviderCall() {
        var stocks = java.util.stream.IntStream.range(0,10).mapToObj(i->"S"+i).toList();
        var metrics = java.util.stream.IntStream.range(0,50).mapToObj(i->"p"+i).toList();
        var batch = new TrendlyneRequestPlanner.Batch(stocks,metrics);
        var table = new StringBuilder("| Symbol | ").append(String.join(" | ",metrics)).append(" |\n|---|")
            .append("---|".repeat(50)).append('\n');
        for (String stock : stocks) table.append("| ").append(stock).append(" |").append(" 1 |".repeat(50)).append('\n');
        assertEquals(500,TrendlyneNumericBatch.normalize(JSON.getNodeFactory().textNode(table.toString()),batch).size());
    }

    @Test void mcpScalarWrapperDecodesSerializedFinancialJsonAndMarkdown() throws Exception {
        var data = JSON.readTree("{\"data\":[{\"nse_code\":\"INFY\",\"roea\":25.4}]}");
        for (String wire : List.of(data.toString(),MARKDOWN,JSON.writeValueAsString(MARKDOWN))) {
            var envelope = JSON.createObjectNode();
            envelope.putObject("structuredContent").put("result",wire);
            envelope.putArray("content").addObject().put("type","text").put("text",wire);
            var parsed = TrendlyneAcceptanceEvidence.payload(envelope);
            assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(parsed));
            assertEquals(1,TrendlyneNumericBatch.normalize(parsed,BATCH).size());
        }
        var listEnvelope = JSON.createObjectNode();
        listEnvelope.putObject("structuredContent").set("result",data.path("data"));
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(
            TrendlyneAcceptanceEvidence.payload(listEnvelope)));
    }

    @Test void textOnlySerializedWrapperDecodesWithoutGuessingFinancialFields() throws Exception {
        var data = JSON.readTree("{\"stock_code\":\"INFY\",\"roea\":25.4}");
        var nested = JSON.createObjectNode().put("result",data.toString());
        var envelope = JSON.createObjectNode();
        envelope.putArray("content").addObject().put("type","text").put("text",nested.toString());
        assertEquals(1,TrendlyneNumericBatch.normalize(
            TrendlyneAcceptanceEvidence.payload(envelope),BATCH).size());
    }

    @Test void wrappedErrorsConflictingContentAndDuplicateJsonKeysAreRejected() throws Exception {
        for (String wire : List.of(
            "{\"status\":\"error\",\"data\":[{\"nse_code\":\"INFY\",\"roea\":25.4}]}",
            "{\"stock_code\":\"INFY\",\"roea\":25.4,\"roea\":99}",
            "{\"stock_code\":\"INFY\",\"roea\":25.4} {}",
            "null")) {
            var envelope = JSON.createObjectNode();
            envelope.putObject("structuredContent").put("result",wire);
            envelope.putArray("content").addObject().put("type","text").put("text",MARKDOWN);
            assertThrows(IllegalStateException.class,()->TrendlyneAcceptanceEvidence.payload(envelope));
        }
        var envelope = JSON.createObjectNode();
        var content = envelope.putArray("content");
        content.addObject().put("type","text").put("text",MARKDOWN);
        content.addObject().put("type","text").put("text",MARKDOWN.replace("25.4","99"));
        assertThrows(IllegalStateException.class,()->TrendlyneAcceptanceEvidence.payload(envelope));
    }

    @Test void nestedWrapperDepthIsBounded() {
        var root = JSON.createObjectNode();
        var wrapper = root.putObject("structuredContent");
        for (int i=0;i<8;i++) wrapper = wrapper.putObject("result");
        wrapper.put("result",MARKDOWN);
        assertThrows(IllegalStateException.class,()->TrendlyneAcceptanceEvidence.payload(root));
    }
}
