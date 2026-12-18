package in.aitradingsystem.provider.trendlyne;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.support.AbstractPostgresIT;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** End to end through the real quota ledger and tables with a captured-shape provider stub. */
class TrendlyneStockSnapshotServiceIT extends AbstractPostgresIT {
    static final ObjectMapper JSON = new ObjectMapper();
    @Autowired JdbcTemplate jdbc;
    @Autowired TrendlyneQuotaLedger ledger;
    @Autowired GoldenSourceRightsRepository rights;
    final List<TrendlyneToolRequest> calls = new ArrayList<>();
    final List<String> responses = new ArrayList<>();
    TrendlyneStockSnapshotService service;

    @BeforeEach void setUp() {
        jdbc.update("DELETE FROM trendlyne_personal_quota_reservation");
        jdbc.update("DELETE FROM trendlyne_stock_metric");
        jdbc.update("DELETE FROM trendlyne_stock_broker");
        jdbc.update("DELETE FROM trendlyne_unresolved_code");
        calls.clear(); responses.clear();
        var gateway = new TrendlynePersonalQuotaGateway(ledger, true,
            new TrendlyneQuotaLedger.Allocation(TrendlyneRequestPlanner.Plan.PRO, 5, 50),
            () -> "https://mcp.trendlyne.com/mcp?token=abcdefghijklmnop1234",
            (url, request, budget) -> {
                calls.add(request);
                try { return JSON.readTree(TrendlyneStockMetricsTest.envelope(responses.removeFirst())); }
                catch (Exception e) { throw new IllegalStateException(e); }
            });
        service = new TrendlyneStockSnapshotService(jdbc, gateway, rights, Clock.systemUTC());
    }

    static String values(String text) throws Exception {
        return JSON.writeValueAsString(Map.of("status", "success", "data", text));
    }

    int reserved() {
        return jdbc.queryForObject("SELECT count(*) FROM trendlyne_personal_quota_reservation", Integer.class);
    }

    @Test void refreshStoresMetricsChargesQuotaAndReusesFreshEvidence() throws Exception {
        assertTrue(service.permitted(), "V176 owner-attested Trendlyne rights must allow retention");
        responses.add(values(TrendlyneStockMetricsTest.SINGLE));
        var first = service.refreshMetrics(List.of("INFY"), 3);
        assertEquals("OK", first.state());
        assertEquals(1, first.callsAttempted());
        assertEquals(1, reserved(), "every provider attempt is charged to the durable ledger");
        var snap = service.snapshots(List.of("INFY")).get("INFY");
        assertEquals(17, snap.metrics().size());
        assertEquals(java.time.LocalDate.of(2026, 12, 18), snap.providerAsOf());

        var again = service.refreshMetrics(List.of("INFY"), 3);
        assertEquals("ALL_FRESH", again.state());
        assertEquals(0, again.callsAttempted());
        assertEquals(1, reserved(), "fresh evidence is reused without another paid call");
    }

    @Test void unresolvedCodeIsRecordedAndBatchRetriedWithoutIt() throws Exception {
        responses.add("{\"status\": \"error\", \"message\": \"Could not resolve stock code(s): TATAMOTORS. [code:1012]\"}");
        responses.add(values(TrendlyneStockMetricsTest.SINGLE));
        var r = service.refreshMetrics(List.of("INFY", "TATAMOTORS"), 2);
        assertEquals(List.of("TATAMOTORS"), r.unresolved());
        assertEquals(2, r.callsAttempted());
        assertEquals(1, calls.get(1).arguments().path("stock_codes").size());
        assertEquals("INFY", calls.get(1).arguments().path("stock_codes").get(0).asText());
        assertTrue(service.snapshots(List.of("TATAMOTORS")).get("TATAMOTORS").unresolved());
        // An unresolved code is skipped (no paid call) until it ages out.
        var skip = service.refreshMetrics(List.of("TATAMOTORS"), 2);
        assertEquals("ALL_FRESH", skip.state());
        assertEquals(2, reserved());
    }

    @Test void callBudgetDefersRemainingBatchesAndQuotaExhaustionStops() throws Exception {
        var codes = new ArrayList<String>();
        for (int i = 0; i < 25; i++) codes.add("S" + i);
        responses.add("{\"status\":\"error\",\"message\":\"temporary [code:5000]\"}");
        var r = service.refreshMetrics(codes, 1);
        assertEquals(1, r.callsAttempted());
        assertEquals(1, reserved());
        // Allocation is 5/day: fill it, then the next attempt is refused without a provider call.
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation DEFAULT VALUES");
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation DEFAULT VALUES");
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation DEFAULT VALUES");
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation DEFAULT VALUES");
        int before = calls.size();
        var exhausted = service.refreshMetrics(codes, 3);
        assertEquals("QUOTA_EXHAUSTED", exhausted.state());
        assertEquals(before, calls.size());
    }

    @Test void brokerConsensusIsStoredAndReusedForAWeek() throws Exception {
        responses.add("status: success\nbrokerSummaryData:\n  broker_avg_target: 1650.0\n  broker_covered: 42\n"
            + "  broker_buy_1Y: 30\n  broker_hold_1Y: 9\n  broker_sell_1Y: 3\nbuySellData:\n  insight: Buy Zone\n");
        assertEquals("UPDATED", service.refreshBroker("INFY"));
        assertEquals("FRESH", service.refreshBroker("INFY"));
        assertEquals(1, reserved());
        var b = service.snapshots(List.of("INFY")).get("INFY").broker();
        assertEquals(42, b.covering());
        assertEquals("Buy Zone", b.buySellZone());
    }

    @Test void staleEvidenceShowsAgeAndBecomesMissingVerdict() throws Exception {
        responses.add(values(TrendlyneStockMetricsTest.SINGLE.replace("2026-12-18", "2026-12-01")));
        service.refreshMetrics(List.of("INFY"), 1);
        var snap = service.snapshots(List.of("INFY")).get("INFY");
        var v = TrendlyneResearchVerdict.evaluate(TrendlyneResearchVerdict.Horizon.SWING, snap.metrics(),
            snap.providerAsOf(), java.time.LocalDate.of(2026, 12, 18));
        assertEquals(TrendlyneResearchVerdict.Effect.MISSING, v.effect());
        assertEquals(17L, v.ageDays());
    }
}
