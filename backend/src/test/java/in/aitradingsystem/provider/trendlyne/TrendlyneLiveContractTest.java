package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Contract shape reproduced from actual SSM provider receipts on 2026-12-15.
 * Values and IDs below are synthetic; no proprietary response dump or secrets. */
class TrendlyneLiveContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> STOCKS = List.of("INFY","TCS","RELIANCE");
    private static final List<String> METRICS = List.of("currentprice","roea","pettm","pbva",
        "tldurabilitymetric","sra","rsi","macd","macdsignal");
    private static final List<String> LABELS = List.of("LTP","ROE Ann. %","PE TTM","PBV Adjusted",
        "Durability Score","Total Rev. Ann.","Day RSI","Day MACD","Day MACD Signal Line");
    private static final String IDENTITY =
        "1|Sample One|INFY|500209|2026-12-15\n2|Sample Two|TCS|532540|2026-12-15\n"
        + "3|Sample Three|RELIANCE|500325|2026-12-15\n\n";
    private static String block(String label,String value) {
        return label+"\nINFY:"+value+"\nTCS:20.20\nRELIANCE:-3.10\n\n---\n\n";
    }
    private static com.fasterxml.jackson.databind.JsonNode payload(String text) {
        var envelope = JSON.createObjectNode();
        var inner = JSON.createObjectNode().put("status","success").put("data",text);
        envelope.putObject("structuredContent").put("result",inner.toString());
        return TrendlyneAcceptanceEvidence.payload(envelope);
    }

    @Test void actualDiscoveredEmptyItemSchemaAcceptsTypedStockValues() throws Exception {
        var schema = JSON.readTree("""
            {"additionalProperties":false,"properties":{"stock_codes":{"items":{},"type":"array"},
            "parameters":{"items":{},"type":"array"}},"required":["stock_codes","parameters"],"type":"object"}
            """);
        assertDoesNotThrow(()->new TrendlyneMcpDiscovery().verifyToolSchema(
            TrendlyneToolRequest.stockValues(STOCKS,METRICS),schema));
    }

    @Test void observedCompactBatchLayoutProducesAll27RequestedObservations() {
        var text=new StringBuilder(IDENTITY);
        // Provider can return metrics in a different order from the request.
        for (int i=LABELS.size()-1;i>=0;i--) text.append(block(LABELS.get(i),i+".25"));
        var batch=new TrendlyneRequestPlanner.Batch(STOCKS,METRICS);
        var values=TrendlyneNumericBatch.normalize(payload(text.toString()),batch);
        assertEquals(27,values.size());
        assertEquals(new TrendlyneNumericBatch.Metric("INFY","roea",new BigDecimal("1.25")),values.get(1));
        assertEquals("RELIANCE",values.get(26).stockCode());
        assertEquals("macdsignal",values.get(26).parameter());
        assertEquals(0,new BigDecimal("-3.10").compareTo(values.get(26).value()));
    }

    @Test void observedCompactSingleMetricWorksForOwnerVerification() {
        String text="1|Sample One|INFY|500209|2026-12-15\n\nROE Ann. %\nINFY:25.40\n\n---";
        assertTrue(TrendlyneAcceptanceEvidence.containsRequestedMetric(payload(text)));
    }

    @Test void compactParserRejectsIdentityAndMetricAmbiguity() {
        var batch=new TrendlyneRequestPlanner.Batch(STOCKS,List.of("roea"));
        String good=block("ROE Ann. %","12.34");
        for (String body:List.of(
            IDENTITY+good+good,IDENTITY+good.replace("TCS:20.20","INFY:20.20"),
            IDENTITY+good.replace("TCS:20.20","OTHER:20.20"),
            IDENTITY+good.replace("ROE Ann. %","ROE Quarterly %"),
            IDENTITY+good.replace("12.34","12.34x"),
            IDENTITY.replace("2026-12-15","2026-99-99")+good,
            IDENTITY+good.replace("---",""))) {
            assertTrue(TrendlyneNumericBatch.normalize(payload(body),batch).isEmpty());
        }
    }

    @Test void compactParserNeverInventsMissingNumericValues() {
        var batch=new TrendlyneRequestPlanner.Batch(STOCKS,List.of("roea"));
        var result=TrendlyneNumericBatch.normalize(payload(IDENTITY+block("ROE Ann. %","None")),batch);
        assertEquals(2,result.size());
        assertTrue(result.stream().noneMatch(v->"INFY".equals(v.stockCode())));
    }
}
