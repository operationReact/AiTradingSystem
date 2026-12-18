package in.aitradingsystem.provider.trendlyne;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Shapes captured from real PRO-plan get_stock_parameter_values / overview responses on
 * 2026-12-18 (labels, separators, identity header, error envelopes). Numbers are synthetic.
 */
class TrendlyneStockMetricsTest {
    static final ObjectMapper JSON = new ObjectMapper();

    static final String SINGLE = "630|Infosys|INFY|500209|2026-12-18\n\nValuation Score\nINFY:44.33\n\n---\n\n"
        + "Total Debt to Total Equity Ann.\nINFY:0.00\n\n---\n\nDurability Score\nINFY:70.00\n\n---\n\n"
        + "Day SMA50\nINFY:1144.06\n\n---\n\nPiotroski Score\nINFY:7.00\n\n---\n\nFair Price 5YrPE Upside%\nINFY:66.74\n\n---\n\n"
        + "Fair Price 5YrPE\nINFY:1826.11\n\n---\n\nInsider & SAST Buys Last Month\nINFY:485609.00\n\n---\n\n"
        + "ROE Ann. %\nINFY:31.70\n\n---\n\nPE TTM\nINFY:14.46\n\n---\n\nROE Ann. 3Y Avg %\nINFY:29.78\n\n---\n\n"
        + "Momentum Score\nINFY:39.60\n\n---\n\n1Yr Chg %\nINFY:-31.64\n\n---\n\nNorm. Momentum Score\nINFY:48.13\n\n---\n\n"
        + "Day RSI\nINFY:39.53\n\n---\n\nDay MACD Signal Line\nINFY:12.05\n\n---\n\nDay SMA200\nINFY:1151.27\n\n---";

    static String envelope(String providerJson) throws Exception {
        var inner = JSON.writeValueAsString(providerJson);
        return "{\"content\":[{\"type\":\"text\",\"text\":" + inner + "}],\"structuredContent\":{\"result\":" + inner
            + "},\"isError\":false}";
    }

    @Test void parsesCapturedSingleStockResponseWithProviderDate() throws Exception {
        var provider = JSON.writeValueAsString(java.util.Map.of("status", "success", "data", SINGLE));
        var payload = TrendlyneStockMetrics.providerPayload(JSON.readTree(envelope(provider)));
        var batch = TrendlyneStockMetrics.parse(payload, List.of("INFY"));
        assertEquals(TrendlyneStockMetrics.Status.OK, batch.status());
        assertEquals(17, batch.metrics().size(), "every requested token parsed");
        assertTrue(batch.skippedLabels().isEmpty());
        var dur = batch.metrics().stream().filter(m -> m.metric().equals("tldurabilitymetric")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("70.00"), dur.value());
        assertEquals(LocalDate.of(2026, 12, 18), dur.providerAsOf());
        assertTrue(batch.metrics().stream().anyMatch(m -> m.metric().equals("yearchangep")
            && m.value().compareTo(new BigDecimal("-31.64")) == 0));
    }

    @Test void parsesBatchSkipsUnknownLabelAndTreatsNoneAsMissing() {
        String text = "630|Infosys|INFY|500209|2026-12-18\n19|TCS|TCS|532540|2026-12-17\n\n"
            + "Durability Score\nINFY:70.00\nTCS:None\n\n---\n\nSome New Metric\nINFY:1\nTCS:2\n\n---\n\n"
            + "Momentum Score\nINFY:39.60\nTCS:55.10\n\n---";
        var batch = TrendlyneStockMetrics.parseText(text, List.of("INFY", "TCS"));
        assertEquals(TrendlyneStockMetrics.Status.OK, batch.status());
        assertEquals(List.of("Some New Metric"), batch.skippedLabels());
        assertEquals(3, batch.metrics().size());
        assertTrue(batch.metrics().stream().anyMatch(m -> m.stockCode().equals("TCS")
            && m.providerAsOf().equals(LocalDate.of(2026, 12, 17))));
    }

    @Test void unrequestedOrDuplicatedCodeFailsClosed() {
        assertEquals(TrendlyneStockMetrics.Status.UNPARSEABLE, TrendlyneStockMetrics.parseText(
            "1|X|WIPRO|500000|2026-12-18\n\nDurability Score\nWIPRO:1\n\n---", List.of("INFY")).status());
        assertEquals(TrendlyneStockMetrics.Status.UNPARSEABLE, TrendlyneStockMetrics.parseText(
            "630|Infosys|INFY|500209|2026-12-18\n\nDurability Score\nTCS:1\n\n---", List.of("INFY")).status());
    }

    @Test void classifiesCapturedUnresolvedCodeAndPlanRestrictionErrors() throws Exception {
        var unresolved = JSON.readTree("{\"status\": \"error\", \"message\": \"Could not resolve stock code(s): TATAMOTORS. [code:1012]\"}");
        var b = TrendlyneStockMetrics.parse(unresolved, List.of("INFY", "TATAMOTORS"));
        assertEquals(TrendlyneStockMetrics.Status.UNRESOLVED_CODES, b.status());
        assertEquals(List.of("TATAMOTORS"), b.unresolvedCodes());
        var restricted = JSON.readTree("{\"status\": \"error\", \"message\": \"This feature is not available on your current plan. Please upgrade. [code:1013]\"}");
        assertEquals(TrendlyneStockMetrics.Status.PLAN_RESTRICTED,
            TrendlyneStockMetrics.parse(restricted, List.of("INFY")).status());
        assertEquals(TrendlyneStockMetrics.Status.PROVIDER_ERROR, TrendlyneStockMetrics.parse(
            JSON.readTree("{\"status\":\"error\",\"message\":\"boom\"}"), List.of("INFY")).status());
    }

    @Test void mcpErrorEnvelopeIsNotAPayload() throws Exception {
        assertNull(TrendlyneStockMetrics.providerPayload(JSON.readTree("{\"isError\":true,\"content\":[]}")));
    }

    @Test void parsesBrokerConsensusAndBuySellZoneFromOverviewSections() {
        String overview = "status: success\nfundamentalData:\n  x: 1\nbrokerSummaryData:\n  broker_average_upside: 18.5\n"
            + "  broker_agg_rating: 4.1\n  broker_avg_target: 1650.0\n  broker_covered: 42\n  broker_buy_1Y: 30\n"
            + "  broker_sell_1Y: 3\n  broker_hold_1Y: 9\n  broker_last_update: 2026-12-16T19:30:00+05:30\n"
            + "corporateInfo:\n  isAvailable: True\nbuySellData:\n  buy_sell_value: 3\n  insight: Strong Buy Zone\n  color: positive\n";
        var b = TrendlyneStockMetrics.broker(overview);
        assertNotNull(b);
        assertEquals(new BigDecimal("1650.0"), b.avgTarget());
        assertEquals(42, b.covering());
        assertEquals(30, b.buy1y());
        assertEquals("Strong Buy Zone", b.buySellZone());
        assertEquals(2026, b.providerUpdatedAt().getYear());
        assertNull(TrendlyneStockMetrics.broker("status: success\nfundamentalData:\n  x: 1\n"));
    }
}
