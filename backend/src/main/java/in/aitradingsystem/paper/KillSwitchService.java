package in.aitradingsystem.paper;

import in.aitradingsystem.audit.AuditService;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Kill switch for new exposure. Activation persists the halt, cancels every pending BUY entry, and leaves
 * closing SELLs available. Holdings bounds on SELL, and the dispatch gate on LIVE, are unchanged.
 *
 * <p>The state lives in {@code trading_control}, so it survives application restarts. Each activation and
 * deactivation is audited with the actor and reason.
 */
@Service
public class KillSwitchService {
    /** Non-terminal entry states that can still add exposure. PARTIALLY_FILLED is included to cancel the remainder. */
    static final List<String> PENDING_ENTRY_STATUSES =
            List.of("NEW", "RISK_APPROVED", "APPROVAL_PENDING", "READY", "PARTIALLY_FILLED");

    private final JdbcClient jdbc;
    private final PaperTradingService trading;
    private final PaperOrderService orders;
    private final AuditService audit;

    public KillSwitchService(JdbcClient jdbc, PaperTradingService trading, PaperOrderService orders,
                             AuditService audit) {
        this.jdbc = jdbc;
        this.trading = trading;
        this.orders = orders;
        this.audit = audit;
    }

    public record Status(boolean halted, String reason, Instant updatedAt, int pendingEntryOrders) {}

    public record Activation(Status status, int pendingFound, int cancelled, List<String> failures) {}

    public Status status() {
        Object[] row = jdbc.sql("SELECT new_orders_halted, reason, updated_at FROM trading_control WHERE id = 1")
            .query((rs, n) -> new Object[]{rs.getBoolean(1), rs.getString(2),
                rs.getObject(3, OffsetDateTime.class)})
            .optional()
            .orElseThrow(() -> new IllegalStateException("Trading control state is unavailable"));
        Instant updated = row[2] == null ? null : ((OffsetDateTime) row[2]).toInstant();
        return new Status((Boolean) row[0], (String) row[1], updated, pendingEntryOrderIds().size());
    }

    /**
     * Activate the kill switch. The halt is persisted before any cancellation, so no new entry can be
     * accepted while pending entries are being cancelled. A per-order failure is recorded and does not stop
     * the remaining cancellations.
     */
    public Activation activate(String reason, String actor) {
        String why = requireText(reason, "reason");
        String who = requireText(actor, "actor");
        trading.setNewOrdersHalted(true, why);
        audit.record("KILL_SWITCH_ACTIVATED", "TRADING_CONTROL", "1", Map.of("actor", who, "reason", why));

        List<UUID> pending = pendingEntryOrderIds();
        int cancelled = 0;
        List<String> failures = new ArrayList<>();
        for (UUID orderId : pending) {
            try {
                orders.cancel(orderId);
                cancelled++;
            } catch (RuntimeException e) {
                failures.add(orderId + ":" + e.getClass().getSimpleName());
            }
        }
        audit.record("KILL_SWITCH_PENDING_ENTRIES_CANCELLED", "TRADING_CONTROL", "1",
            Map.of("actor", who, "found", pending.size(), "cancelled", cancelled, "failed", failures.size()));
        return new Activation(status(), pending.size(), cancelled, List.copyOf(failures));
    }

    /** Deactivate the kill switch. New entries are accepted again; the reason and actor are audited. */
    public Status deactivate(String reason, String actor) {
        String why = requireText(reason, "reason");
        String who = requireText(actor, "actor");
        trading.setNewOrdersHalted(false, why);
        audit.record("KILL_SWITCH_DEACTIVATED", "TRADING_CONTROL", "1", Map.of("actor", who, "reason", why));
        return status();
    }

    List<UUID> pendingEntryOrderIds() {
        return jdbc.sql("""
                SELECT id FROM paper_order
                 WHERE side = 'BUY' AND status IN (:statuses)
                 ORDER BY id
                """)
            .param("statuses", PENDING_ENTRY_STATUSES)
            .query(UUID.class).list();
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank() || value.trim().length() > 200) {
            throw new IllegalArgumentException(field + " is required (1-200 characters)");
        }
        return value.trim();
    }
}
