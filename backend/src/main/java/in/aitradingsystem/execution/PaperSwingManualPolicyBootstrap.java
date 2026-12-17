package in.aitradingsystem.execution;

import in.aitradingsystem.audit.AuditService;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Opt-in, idempotent PAPER-only execution policy for manually approved swing (DELIVERY) orders
 * submitted through the standard PAPER order API (risk strategy {@code PAPER_MANUAL}).
 *
 * <p>It is scoped to execution_mode PAPER, strategy PAPER_MANUAL and trading_style SWING, so it never
 * resolves for LIVE execution, for automated strategies or for INTRADAY products. Every entry and exit
 * order it covers requires manual approval. The hard risk rules (risk_policy_config) are unchanged.
 */
@Component
@ConditionalOnProperty(name = "app.paper.swing-manual-policy.enabled", havingValue = "true")
public class PaperSwingManualPolicyBootstrap {
    public static final int POLICY_VERSION = 917801;
    public static final String CREATED_BY = "PAPER_SWING_MANUAL_POLICY_V1";
    public static final String STRATEGY = "PAPER_MANUAL";
    public static final BigDecimal MAX_ORDER_NOTIONAL_INR = new BigDecimal("10000.00");
    public static final int MAX_DAILY_TRADES = 2;
    public static final BigDecimal MAX_GROSS_EXPOSURE_INR = new BigDecimal("20000.00");
    public static final BigDecimal MAX_DAILY_LOSS_INR = new BigDecimal("1000.00");
    public static final LocalTime SESSION_START_IST = LocalTime.of(9, 20);
    public static final LocalTime SESSION_END_IST = LocalTime.of(15, 15);

    private final JdbcClient jdbc;
    private final AuditService audit;

    public PaperSwingManualPolicyBootstrap(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void ensurePolicy() {
        UUID id = UUID.nameUUIDFromBytes(("paper-swing-manual-policy:" + POLICY_VERSION).getBytes());
        int inserted = jdbc.sql("""
                INSERT INTO execution_policy (
                    id, policy_version, execution_mode, strategy, trading_style, approval_mode,
                    max_order_notional, max_daily_trades, max_gross_exposure, max_daily_loss,
                    symbol_allowlist, symbol_denylist, session_start, session_end,
                    active, effective_from, created_by)
                VALUES (:id, :version, 'PAPER', :strategy, 'SWING', 'MANUAL',
                        :notional, :trades, :gross, :loss, '[]'::jsonb, '[]'::jsonb, :start, :end,
                        TRUE, now(), :createdBy)
                ON CONFLICT (policy_version) DO NOTHING
                """)
            .param("id", id).param("version", POLICY_VERSION).param("strategy", STRATEGY)
            .param("notional", MAX_ORDER_NOTIONAL_INR).param("trades", MAX_DAILY_TRADES)
            .param("gross", MAX_GROSS_EXPOSURE_INR).param("loss", MAX_DAILY_LOSS_INR)
            .param("start", SESSION_START_IST).param("end", SESSION_END_IST)
            .param("createdBy", CREATED_BY)
            .update();
        if (inserted == 1) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("policyVersion", POLICY_VERSION);
            details.put("executionMode", "PAPER");
            details.put("strategy", STRATEGY);
            details.put("tradingStyle", "SWING");
            details.put("approvalMode", "MANUAL");
            details.put("maxOrderNotionalInr", MAX_ORDER_NOTIONAL_INR);
            details.put("maxDailyTrades", MAX_DAILY_TRADES);
            details.put("maxGrossExposureInr", MAX_GROSS_EXPOSURE_INR);
            details.put("maxDailyLossInr", MAX_DAILY_LOSS_INR);
            details.put("sessionIst", SESSION_START_IST + "-" + SESSION_END_IST);
            audit.record("PAPER_SWING_MANUAL_POLICY_CREATED", "EXECUTION_POLICY", id.toString(), details);
        }
    }
}
