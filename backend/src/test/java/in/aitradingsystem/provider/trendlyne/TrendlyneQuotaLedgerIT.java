package in.aitradingsystem.provider.trendlyne;

import in.aitradingsystem.support.AbstractPostgresIT;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

class TrendlyneQuotaLedgerIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired TrendlyneQuotaLedger ledger;
    private static final TrendlyneRequestPlanner.Plan PRO = TrendlyneRequestPlanner.Plan.PRO;

    @BeforeEach void reset() {
        jdbc.update("DELETE FROM trendlyne_personal_quota_reservation");
    }

    @Test void reservationsSurviveNewServiceInstance() {
        var cap = new TrendlyneQuotaLedger.Allocation(PRO,1,10);
        assertTrue(ledger.reserve(cap).accepted());
        var second = new TrendlyneQuotaLedger(jdbc,manager);
        var denied = second.reserve(cap);
        assertFalse(denied.accepted());
        assertEquals(1,denied.used24h());
        assertEquals(1,denied.used31d());
    }

    @Test void concurrentReservationsCannotOverspend() throws Exception {
        var cap = new TrendlyneQuotaLedger.Allocation(PRO,1,1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> ledger.reserve(cap));
            var second = pool.submit(() -> ledger.reserve(cap));
            assertNotEquals(first.get(20,TimeUnit.SECONDS).accepted(),second.get(20,TimeUnit.SECONDS).accepted());
        }
        assertEquals(1,jdbc.queryForObject(
            "SELECT count(*) FROM trendlyne_personal_quota_reservation",Integer.class));
    }

    @Test void rollingWindowsEnforceMonthlyAndExcludeExpiredReservations() {
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation(reserved_at) VALUES (clock_timestamp()-interval '2 days'),(clock_timestamp()-interval '32 days')");
        var denied = ledger.reserve(new TrendlyneQuotaLedger.Allocation(PRO,1,1));
        assertFalse(denied.accepted());
        assertEquals(0,denied.used24h());
        assertEquals(1,denied.used31d());
        var accepted = ledger.reserve(new TrendlyneQuotaLedger.Allocation(PRO,1,2));
        assertTrue(accepted.accepted());
        assertEquals(2,accepted.used31d());
    }

    @Test void rejectsExcessiveAllocationAndAllowsZeroBudget() {
        assertThrows(IllegalArgumentException.class, () -> new TrendlyneQuotaLedger.Allocation(PRO,401,2000));
        assertThrows(IllegalArgumentException.class, () -> new TrendlyneQuotaLedger.Allocation(PRO,400,2001));
        assertFalse(ledger.reserve(new TrendlyneQuotaLedger.Allocation(PRO,0,0)).accepted());
    }

    @Test void usageSnapshotDoesNotReserveAndExcludesExpiredRows() {
        jdbc.update("INSERT INTO trendlyne_personal_quota_reservation(reserved_at) VALUES (clock_timestamp()),(clock_timestamp()-interval '2 days'),(clock_timestamp()-interval '32 days')");
        assertEquals(new TrendlyneQuotaLedger.Usage(1,2),ledger.usage());
        assertEquals(new TrendlyneQuotaLedger.Usage(1,2),ledger.usage());
        assertEquals(3,jdbc.queryForObject("SELECT count(*) FROM trendlyne_personal_quota_reservation",Integer.class));
    }
}
