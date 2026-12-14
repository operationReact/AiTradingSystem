package in.aitradingsystem.provider.trendlyne;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Durable MintTick-local call reservations. Rolling 24h/31d windows are
 * conservative policy windows, not claims about vendor reset timestamps.
 * No defaults: caller supplies an explicit local allocation after reconciling
 * account-wide usage. Every attempt is charged, even on upstream failure.
 */
@Service
public class TrendlyneQuotaLedger {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public TrendlyneQuotaLedger(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record Allocation(TrendlyneRequestPlanner.Plan plan, int daily, int monthly) {
        public Allocation {
            if (plan == null || daily < 0 || monthly < 0 || daily > plan.dailyLimit
                    || monthly > plan.monthlyLimit || daily > monthly)
                throw new IllegalArgumentException("Invalid personal research allocation");
        }
    }

    public record Reservation(boolean accepted, int used24h, int used31d) {}
    public record Usage(int used24h, int used31d) {}

    /** Read-only local snapshot, not a reservation or provider-account counter. */
    public Usage usage() {
        return jdbc.queryForObject("""
            SELECT count(*) FILTER (WHERE reserved_at > statement_timestamp() - interval '24 hours') AS daily,
                   count(*) AS monthly
              FROM trendlyne_personal_quota_reservation
             WHERE reserved_at > statement_timestamp() - interval '31 days'
               AND EXISTS (SELECT 1 FROM trendlyne_personal_quota_guard WHERE id = 1)
            HAVING EXISTS (SELECT 1 FROM trendlyne_personal_quota_guard WHERE id = 1)
            """, (rs, row) -> new Usage(rs.getInt("daily"),rs.getInt("monthly")));
    }

    /** Serialized across instances using the guard row; commit precedes returning an accepted reservation. */
    public Reservation reserve(Allocation allocation) {
        if (allocation == null) throw new IllegalArgumentException("Missing quota allocation");
        return transactions.execute(status -> {
            Integer guard = jdbc.queryForObject(
                "SELECT id FROM trendlyne_personal_quota_guard WHERE id = 1 FOR UPDATE", Integer.class);
            if (guard == null || guard != 1) throw new IllegalStateException("Quota guard unavailable");
            Reservation current = jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE reserved_at > clock_timestamp() - interval '24 hours') AS daily,
                       count(*) AS monthly
                FROM trendlyne_personal_quota_reservation
                WHERE reserved_at > clock_timestamp() - interval '31 days'
                """, (rs, row) -> new Reservation(false, rs.getInt("daily"), rs.getInt("monthly")));
            if (current == null) throw new IllegalStateException("Quota ledger unavailable");
            if (current.used24h() >= allocation.daily() || current.used31d() >= allocation.monthly())
                return current;
            int inserted = jdbc.update("INSERT INTO trendlyne_personal_quota_reservation DEFAULT VALUES");
            if (inserted != 1) throw new IllegalStateException("Quota reservation unavailable");
            return new Reservation(true, current.used24h()+1, current.used31d()+1);
        });
    }
}
