package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Opt-in, persistent and owner-scoped virtual F&O scheduler. NEVER a broker order. */
@Service
@EnableScheduling
@ConditionalOnProperty(
    name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled"},
    havingValue="true")
public class CustomerMindFnoPaperAutomationService {
    private final JdbcClient jdbc;
    private final CustomerPaperFnoCapabilityController capability;
    private final CustomerMindFnoPaperCycleService cycles;
    private final Clock clock;
    private final MarketSessionCalendar sessionCalendar;

    public record State(UUID roomId,boolean enabled,Instant nextRunAt,
        Instant lastRunAt,String lastStatus,String lastReason,boolean liveMoney,boolean entriesPaused) {}
    public record BasketLeg(String instrumentKey,String optionType,java.math.BigDecimal strike,
        int signedQuantity,java.math.BigDecimal entryPrice,java.math.BigDecimal exitPrice,java.time.LocalDate expiry,java.time.LocalDate settlementExpiry) {}
    private record BasketLegRow(UUID basketId,BasketLeg leg) {}
    public record History(UUID id,Instant evaluatedAt,String status,String reasonCode,
        String action,String strategyId,String instrumentKey,UUID fillId,
        Long realizedPnlDeltaPaise,Long cashAfterPaise,
        String orderReconciliation,String walletReconciliation,boolean liveMoney,List<BasketLeg> basketLegs) {}
    // Exact database lease token fences stale workers after reassignment.
    private record Due(UUID room,UUID owner,Instant leaseUntil) {}

    public CustomerMindFnoPaperAutomationService(JdbcClient jdbc,
            CustomerPaperFnoCapabilityController capability,
            CustomerMindFnoPaperCycleService cycles, Clock clock,
            MarketSessionCalendar sessionCalendar) {
        this.jdbc=jdbc; this.capability=capability; this.cycles=cycles; this.clock=clock;
        this.sessionCalendar=sessionCalendar;
    }

    public State state(UUID owner, UUID room) {
        verifyRoom(owner,room);
        return jdbc.sql("""
            SELECT enabled,next_run_at,last_run_at,last_status,last_reason,entries_paused
            FROM mind_fno_paper_automation WHERE room_id=:room AND user_id=:owner
            """).param("owner",owner).param("room",room)
            .query((rs,i)->new State(room,rs.getBoolean("enabled"),
                rs.getTimestamp("next_run_at").toInstant(),
                rs.getTimestamp("last_run_at")==null?null:
                    rs.getTimestamp("last_run_at").toInstant(),
                rs.getString("last_status"),rs.getString("last_reason"),false,rs.getBoolean("entries_paused")))
            .optional().orElse(new State(room,false,null,null,null,null,false,false));
    }

    public State setEnabled(UUID owner,UUID room,boolean enabled) {
        verifyRoom(owner,room);
        if (enabled && !capability.internalCapability(owner,room).paperConfigured())
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Verified F&O display and PAPER usage rights required");
        jdbc.sql("""
            INSERT INTO mind_fno_paper_automation(room_id,user_id,enabled,next_run_at)
            VALUES(:room,:owner,:enabled,NOW())
            ON CONFLICT(room_id) DO UPDATE SET
                enabled=EXCLUDED.enabled,next_run_at=NOW(),
                lease_until=NULL,updated_at=NOW()
            WHERE mind_fno_paper_automation.user_id=EXCLUDED.user_id
            """).param("room",room).param("owner",owner)
            .param("enabled",enabled).update();
        return state(owner,room);
    }

    /** Soft pause does not change worker opt-in or emergency/audit stop. */
    public State pauseEntries(UUID owner,UUID room,boolean paused){
        verifyRoom(owner,room);
        int updated=jdbc.sql("""
            UPDATE mind_fno_paper_automation SET entries_paused=:paused,updated_at=NOW()
            WHERE room_id=:room AND user_id=:owner AND enabled=TRUE
            """).param("room",room).param("owner",owner).param("paused",paused).update();
        if(updated!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Position worker is not running");
        return state(owner,room);
    }

    public record PositionEvent(UUID basketId,Instant evaluatedAt,String status,String reason) {}

    public List<PositionEvent> positionEvents(UUID owner,UUID room,UUID basket){
        verifyRoom(owner,room);
        return jdbc.sql("""
            SELECT e.basket_id,e.evaluated_at,e.status,e.reason
            FROM mind_option_position_event e JOIN mind_option_paper_basket b ON b.id=e.basket_id
            WHERE b.room_id=:room AND b.user_id=:owner AND b.id=:basket
            ORDER BY e.id DESC LIMIT 200
            """).param("room",room).param("owner",owner).param("basket",basket)
            .query((rs,i)->new PositionEvent(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getString(3),rs.getString(4))).list();
    }

    public List<History> history(UUID owner,UUID room) {
        verifyRoom(owner,room);
        var legs=jdbc.sql("""
            SELECT b.id,l.instrument_key,l.option_type,l.strike,l.signed_quantity,l.entry_price,l.exit_price,l.expiry,l.settlement_expiry
            FROM mind_option_paper_basket b JOIN mind_option_paper_basket_leg l ON l.basket_id=b.id
            WHERE b.room_id=:room AND b.user_id=:owner AND b.id IN (
                SELECT fill_id FROM (SELECT fill_id FROM mind_fno_paper_cycle_event
                    WHERE room_id=:room AND user_id=:owner ORDER BY created_at DESC,id DESC LIMIT 40) recent)
            ORDER BY b.id,l.instrument_key
            """).param("room",room).param("owner",owner).query((rs,i)->new BasketLegRow(rs.getObject(1,UUID.class),
                new BasketLeg(rs.getString(2),rs.getString(3),rs.getBigDecimal(4),rs.getInt(5),rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getObject(8,java.time.LocalDate.class),rs.getObject(9,java.time.LocalDate.class)))).list();
        var byBasket=legs.stream().collect(java.util.stream.Collectors.groupingBy(BasketLegRow::basketId,
            java.util.stream.Collectors.mapping(BasketLegRow::leg,java.util.stream.Collectors.toList())));
        return jdbc.sql("""
            SELECT id,evaluated_at,status,reason_code,action,strategy_id,
                instrument_key,fill_id,realized_pnl_delta_paise,cash_after_paise,
                order_reconciliation,wallet_reconciliation
            FROM mind_fno_paper_cycle_event WHERE user_id=:owner AND room_id=:room
            ORDER BY created_at DESC,id DESC LIMIT 40
            """).param("owner",owner).param("room",room)
            .query((rs,i)->new History(rs.getObject("id",UUID.class),
                rs.getTimestamp("evaluated_at").toInstant(),
                rs.getString("status"),rs.getString("reason_code"),
                rs.getString("action"),rs.getString("strategy_id"),
                rs.getString("instrument_key"),rs.getObject("fill_id",UUID.class),
                (Long)rs.getObject("realized_pnl_delta_paise"),
                (Long)rs.getObject("cash_after_paise"),
                rs.getString("order_reconciliation"),
                rs.getString("wallet_reconciliation"),false,byBasket.getOrDefault(rs.getObject("fill_id",UUID.class),List.of()))).list();
    }

    public record OpportunityAudit(Instant evaluatedAt,String symbol,String strategy,String researchReason,
        String executionStatus,String executionReason,UUID basketId,Instant enteredAt,Instant closedAt,Long realizedPnlPaise,
        String entryAudit,String walletAudit,boolean liveMoney){}
    /** Every recent qualified Mind plan is visible, including those that never received a fill. */
    @org.springframework.beans.factory.annotation.Value("${minttick.owner-feed.user-id:}")
    private String forwardOwner="";
    public List<OpportunityAudit> opportunityAudit(UUID owner,UUID room){
        verifyRoom(owner,room);
        if(!owner.toString().equalsIgnoreCase(forwardOwner))return List.of();
        String focus=jdbc.sql("""
            SELECT focus FROM customer_trading_room WHERE id=:room AND user_id=:owner AND mode='PAPER'
                AND (( (mind_engine='OPTIONS_INTRADAY' OR (mind_engine IS NULL AND name='Mind Auto · F&O Intraday')) AND focus='INTRADAY')
                    OR ((mind_engine='OPTIONS_POSITIONAL' OR (mind_engine IS NULL AND name='Mind Auto · F&O Positional')) AND focus='SWING'))
            """).param("room",room).param("owner",owner).query(String.class).optional().orElse(null);
        if(focus==null)return List.of();
        String engine="SWING".equals(focus)?"OPTIONS_POSITIONAL":"OPTIONS_INTRADAY";
        return jdbc.sql("""
            SELECT o.evaluated_at,o.symbol,o.strategy,o.reason,
                COALESCE(e.status,a.status,CASE WHEN o.evaluated_at<NOW()-INTERVAL '90 seconds' THEN 'MISSED' ELSE 'PENDING' END),
                COALESCE(a.reason,CASE WHEN o.evaluated_at<NOW()-INTERVAL '90 seconds' THEN 'NO_EXECUTION_ATTEMPT_BEFORE_EXPIRY' ELSE 'AWAITING_WORKER' END),
                b.id,b.created_at,b.closed_at,b.realized_pnl_paise,e.order_reconciliation,e.wallet_reconciliation
            FROM mind_engine_observation o
            LEFT JOIN mind_option_forward_attempt a ON a.room_id=:room AND a.user_id=:owner AND a.engine=o.engine
                AND a.cycle_at=o.cycle_at AND a.symbol=o.symbol AND a.strategy=o.strategy
            LEFT JOIN mind_option_paper_basket b ON b.id=a.basket_id AND b.room_id=:room AND b.user_id=:owner
            LEFT JOIN LATERAL (SELECT status,order_reconciliation,wallet_reconciliation FROM mind_fno_paper_cycle_event c
                WHERE c.room_id=:room AND c.user_id=:owner AND c.fill_id=b.id AND c.action='ENTER'
                ORDER BY c.created_at DESC LIMIT 1) e ON TRUE
            WHERE o.engine=:engine AND o.status='RESEARCH_CANDIDATE' AND o.option_plan IS NOT NULL
              AND o.evaluated_at<=NOW() AND o.evaluated_at>=NOW()-INTERVAL '7 days'
            ORDER BY o.evaluated_at DESC,o.symbol,o.strategy LIMIT 100
            """).param("room",room).param("owner",owner).param("engine",engine).query((rs,i)->new OpportunityAudit(
                rs.getTimestamp(1).toInstant(),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),
                rs.getObject(7,UUID.class),rs.getTimestamp(8)==null?null:rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),(Long)rs.getObject(10),
                rs.getString(11),rs.getString(12),false)).list();
    }

    public record StrategyPerformance(String strategyId,long openCount,long closedCount,long wins,long losses,
        long realizedPnlPaise,long closedFeesPaise,boolean liveMoney) {}
    public List<StrategyPerformance> performance(UUID owner,UUID room) {
        verifyRoom(owner,room);
        // Read durable basket rows rather than the bounded recent-cycle journal.
        // Realized values include estimated fees; open baskets are not marked to market here.
        return jdbc.sql("""
            SELECT strategy_id,COUNT(*) FILTER (WHERE closed_at IS NULL) AS open_count,
              COUNT(*) FILTER (WHERE closed_at IS NOT NULL) AS closed_count,
              COUNT(*) FILTER (WHERE realized_pnl_paise>0) AS wins,
              COUNT(*) FILTER (WHERE realized_pnl_paise<0) AS losses,
              COALESCE(SUM(realized_pnl_paise),0)::bigint AS net,
              COALESCE(SUM(entry_fees_paise+exit_fees_paise) FILTER (WHERE closed_at IS NOT NULL),0)::bigint AS fees
            FROM mind_option_paper_basket WHERE room_id=:room AND user_id=:owner
            GROUP BY strategy_id ORDER BY strategy_id
            """).param("room",room).param("owner",owner)
            .query((rs,i)->new StrategyPerformance(rs.getString(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),
                rs.getLong(5),rs.getLong(6),rs.getLong(7),false)).list();
    }

    public record StrategyAnalytics(List<MindOptionStrategyAnalytics.Metrics> strategies,
        List<MindOptionStrategyCatalog.Entry> catalog,int minimumSample,boolean liveMoney,
        List<MindOptionStrategyAnalytics.Metrics> byRegime,List<MindOptionStrategyAnalytics.Allocation> advisoryAllocation,
        List<Adjustment> recentAdjustments,List<MindOptionForwardLearning.Evidence> forwardEvidence,
        List<MindOptionForwardLearning.ExpiryEvidence> expiryEvidence) {
        public StrategyAnalytics(List<MindOptionStrategyAnalytics.Metrics> strategies,
            List<MindOptionStrategyCatalog.Entry> catalog,int minimumSample,boolean liveMoney,
            List<MindOptionStrategyAnalytics.Metrics> byRegime,List<MindOptionStrategyAnalytics.Allocation> advisoryAllocation,
            List<Adjustment> recentAdjustments){
            this(strategies,catalog,minimumSample,liveMoney,byRegime,advisoryAllocation,recentAdjustments,List.of(),List.of());
        }
        public StrategyAnalytics(List<MindOptionStrategyAnalytics.Metrics> strategies,
            List<MindOptionStrategyCatalog.Entry> catalog,int minimumSample,boolean liveMoney,
            List<MindOptionStrategyAnalytics.Metrics> byRegime,List<MindOptionStrategyAnalytics.Allocation> advisoryAllocation,
            List<Adjustment> recentAdjustments,List<MindOptionForwardLearning.Evidence> forwardEvidence){
            this(strategies,catalog,minimumSample,liveMoney,byRegime,advisoryAllocation,recentAdjustments,forwardEvidence,List.of());
        }
    }
    public record Adjustment(UUID basketId,String strategyId,String underlyingKey,String kind,String reason,Instant decidedAt,
        java.math.BigDecimal deltaBefore,java.math.BigDecimal deltaAfter,long flowPaise,long feesPaise,long lockedAfterPaise) {}
    /** Descriptive closed-basket statistics; ranking and sizing are unchanged by this read. */
    public StrategyAnalytics analytics(UUID owner,UUID room) {
        verifyRoom(owner,room);
        var rows=jdbc.sql("""
            SELECT b.strategy_id,b.realized_pnl_paise,b.locked_paise,
              COALESCE(b.entry_fees_paise,0)+COALESCE(b.exit_fees_paise,0)+COALESCE(b.adjustment_fees_paise,0),b.closed_at,b.entry_regime,
              (SELECT COALESCE(SUM(COALESCE(l.entry_half_spread_paise,0)+COALESCE(l.exit_half_spread_paise,0)),0)
                 FROM mind_option_paper_basket_leg l WHERE l.basket_id=b.id)::bigint
            FROM mind_option_paper_basket b WHERE b.room_id=:room AND b.user_id=:owner
              AND b.closed_at IS NOT NULL AND b.realized_pnl_paise IS NOT NULL
            ORDER BY b.closed_at,b.id LIMIT 5000
            """).param("room",room).param("owner",owner)
            .query((rs,i)->new MindOptionStrategyAnalytics.Outcome(rs.getString(1),rs.getLong(2),rs.getLong(3),
                rs.getLong(4),rs.getTimestamp(5).toInstant(),rs.getString(6),rs.getLong(7))).list();
        var adjustments=jdbc.sql("""
            SELECT a.basket_id,b.strategy_id,b.underlying_key,a.kind,a.reason,a.decided_at,a.net_delta_before,a.net_delta_after,
              a.flow_paise,a.fees_paise,a.locked_after_paise
            FROM mind_option_paper_basket_adjustment a JOIN mind_option_paper_basket b ON b.id=a.basket_id
            WHERE b.room_id=:room AND b.user_id=:owner ORDER BY a.decided_at DESC,a.id LIMIT 50
            """).param("room",room).param("owner",owner)
            .query((rs,i)->new Adjustment(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getTimestamp(6).toInstant(),rs.getBigDecimal(7),rs.getBigDecimal(8),rs.getLong(9),rs.getLong(10),rs.getLong(11))).list();
        var strategies=MindOptionStrategyAnalytics.compute(rows);
        var evidence=forwardEvidence(owner,room);
        return new StrategyAnalytics(strategies,MindOptionStrategyCatalog.ENTRIES,
            MindOptionStrategyAnalytics.MIN_SAMPLE,false,MindOptionStrategyAnalytics.byRegime(rows),
            MindOptionStrategyAnalytics.advisoryAllocation(strategies),adjustments,MindOptionForwardLearning.summarize(evidence.stream().map(MindOptionForwardLearning.ExpiryOutcome::outcome).toList()),
            MindOptionForwardLearning.summarizeByExpiry(evidence));
    }

    // Only actual virtual baskets with reconciled entry AND exit receipts;
    // never use research candidates, hypothetical fills, manually placed orders or open P&L.
    // Bounded latest 5000 observations; reports automatically refresh with the existing analytics read.
    private List<MindOptionForwardLearning.ExpiryOutcome> forwardEvidence(UUID owner,UUID room){
        var rows=jdbc.sql("""
            SELECT b.strategy_id,b.entry_regime,b.exit_profile,b.realized_pnl_paise,b.locked_paise,b.closed_at,
                   b.underlying_key,b.expiry,b.created_at
            FROM mind_option_paper_basket b
            WHERE b.room_id=:room AND b.user_id=:owner AND b.exit_profile IS NOT NULL
              AND b.closed_at IS NOT NULL AND b.realized_pnl_paise IS NOT NULL AND b.locked_paise>0
              AND b.strategy_id NOT IN ('strategy.STR-187','strategy.STR-188','strategy.STR-189')
              AND EXISTS (SELECT 1 FROM mind_fno_paper_cycle_event c WHERE c.room_id=b.room_id
                AND c.user_id=b.user_id AND c.fill_id=b.id AND c.action='ENTER' AND c.status='FILLED_RECONCILED')
              AND EXISTS (SELECT 1 FROM mind_fno_paper_cycle_event c WHERE c.room_id=b.room_id
                AND c.user_id=b.user_id AND c.fill_id=b.id AND c.action='EXIT' AND c.status='FILLED_RECONCILED')
            ORDER BY b.closed_at DESC,b.id DESC LIMIT 5000
            """).param("room",room).param("owner",owner)
            .query((rs,i)->new MindOptionForwardLearning.ExpiryOutcome(rs.getString(7),rs.getObject(8,java.time.LocalDate.class),rs.getTimestamp(9).toInstant(),
                new MindOptionForwardLearning.Outcome(rs.getString(1),rs.getString(2),rs.getString(3),
                    rs.getLong(4),rs.getLong(5),rs.getTimestamp(6).toInstant()))).list();
        return rows;
    }

    void verifyRoom(UUID owner,UUID room) {
        if(owner==null||room==null)throw new ResponseStatusException(
            HttpStatus.UNAUTHORIZED,"Customer required");
        boolean valid=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_trading_room
              WHERE id=:room AND user_id=:owner AND mode='PAPER'
                AND status='PAPER_FUNDED' AND archived_at IS NULL AND market_scope='FNO' AND (mind_engine IS NULL OR mind_engine IN ('OPTIONS_INTRADAY','OPTIONS_POSITIONAL'))
                AND focus IN ('INTRADAY','SWING'))
            """).param("room",room).param("owner",owner)
            .query(Boolean.class).single();
        if(!valid)throw new ResponseStatusException(HttpStatus.NOT_FOUND,
            "Funded F&O PAPER room unavailable");
    }

    @Scheduled(fixedDelayString="${app.mind.option-paper.poll-ms:2000}",
        scheduler=in.aitradingsystem.config.SchedulingConfig.OPTION_PAPER)
    public void poll() {
        // Off-session only claim expired baskets with attested settlement evidence.
        // The basket service independently prohibits off-session quote fills and entries.
        boolean sessionOpen=sessionCalendar.isInsideFnoSession(clock.instant());
        // DB claim serializes workers across application replicas.
        List<Due> claims=jdbc.sql("""
            WITH due AS (
              SELECT room_id FROM mind_fno_paper_automation
              WHERE enabled=TRUE AND next_run_at<=NOW()
                AND (lease_until IS NULL OR lease_until<NOW())
                AND (:sessionOpen OR EXISTS (
                  SELECT 1 FROM mind_option_paper_basket b JOIN mind_option_nifty_settlement s ON s.underlying_key=b.underlying_key AND s.expiry=b.expiry
                  WHERE b.room_id=mind_fno_paper_automation.room_id AND b.user_id=mind_fno_paper_automation.user_id
                    AND b.closed_at IS NULL AND s.recorded_at<=NOW()
                    AND NOT EXISTS(SELECT 1 FROM mind_option_paper_basket_leg l
                       LEFT JOIN mind_option_nifty_settlement ls ON ls.underlying_key=b.underlying_key AND ls.expiry=l.expiry
                       WHERE l.basket_id=b.id AND (ls.expiry IS NULL OR ls.recorded_at>NOW()))))
              ORDER BY next_run_at,room_id FOR UPDATE SKIP LOCKED LIMIT 10
            )
            UPDATE mind_fno_paper_automation w
            SET lease_until=NOW()+INTERVAL '90 seconds',
                next_run_at=NOW()+CASE WHEN EXISTS (
                    SELECT 1 FROM customer_trading_room r WHERE r.id=w.room_id AND r.user_id=w.user_id
                      AND (r.mind_engine='OPTIONS_INTRADAY' OR (r.mind_engine IS NULL AND r.name='Mind Auto · F&O Intraday')) AND r.mode='PAPER' AND r.focus='INTRADAY')
                    THEN INTERVAL '2 seconds' ELSE INTERVAL '20 seconds' END,updated_at=NOW()
            FROM due WHERE w.room_id=due.room_id
            RETURNING w.room_id,w.user_id,w.lease_until
            """).param("sessionOpen",sessionOpen).query((rs,i)->new Due(
                rs.getObject("room_id",UUID.class),
                rs.getObject("user_id",UUID.class),
                rs.getTimestamp("lease_until").toInstant())).list();
        for (Due due:claims) {
            try { runClaimed(due); }
            catch(RuntimeException failure) {
                // On database failure the lease expires; do not attempt a new
                // order before the prior outcome can be reconciled.
                jdbc.sql("""
                    UPDATE mind_fno_paper_automation SET enabled=FALSE,
                        last_status='UNKNOWN',last_reason='CYCLE_JOURNAL_FAILED',
                        lease_until=NULL,updated_at=NOW()
                    WHERE room_id=:room AND user_id=:owner
                      AND lease_until=:lease AND enabled=TRUE
                    """).param("room",due.room()).param("owner",due.owner())
                        .param("lease",java.sql.Timestamp.from(due.leaseUntil())).update();
            }
        }
    }

    private void runClaimed(Due due) {
        CustomerMindFnoPaperCycleService.CycleResult result=runOrAbstain(due);
        boolean uncertain="UNKNOWN".equals(result.status())
            || result.status().startsWith("FILLED_AUDIT_")
            || "PAPER_RECONCILIATION_MISMATCH".equals(result.reasonCode());
        // This is ONE atomic PostgreSQL statement. An older process must not
        // journal or clear an expired/reassigned lease, nor overwrite a newer
        // worker's status. INSERT happens only if the UPDATE returns the
        // exact currently-owned lease; failed inserts roll back the UPDATE.
        jdbc.sql("""
            WITH accepted AS (
              UPDATE mind_fno_paper_automation SET
                lease_until=NULL,last_status=:status,last_reason=:reason,
                last_run_at=:at,
                enabled=CASE WHEN :uncertain THEN FALSE ELSE enabled END,
                updated_at=NOW()
              WHERE room_id=:room AND user_id=:owner AND enabled=TRUE
                AND lease_until=:lease AND lease_until>NOW()
              RETURNING room_id,user_id
            )
            INSERT INTO mind_fno_paper_cycle_event(
                id,room_id,user_id,evaluated_at,status,reason_code,action,
                strategy_id,instrument_key,fill_id,realized_pnl_delta_paise,
                cash_after_paise,order_reconciliation,wallet_reconciliation)
            SELECT :id,accepted.room_id,accepted.user_id,:evaluated,:status,
                :reason,:action,:strategy,:instrument,:fill,:pnl,:cash,
                :orders,:wallet
            FROM accepted
            """).param("id",UUID.randomUUID()).param("room",due.room())
            .param("owner",due.owner()).param("lease",java.sql.Timestamp.from(due.leaseUntil()))
            .param("at",java.sql.Timestamp.from(clock.instant()))
            .param("evaluated",java.sql.Timestamp.from(result.evaluatedAt()))
            .param("uncertain",uncertain)
            .param("status",result.status()).param("reason",result.reasonCode())
            .param("action",result.action()).param("strategy",result.strategyId())
            .param("instrument",result.instrumentKey()).param("fill",result.fillId())
            .param("pnl",result.realizedPnlDeltaPaise())
            .param("cash",result.walletCashAfterPaise())
            .param("orders",result.orderReconciliation())
            .param("wallet",result.walletReconciliation()).update();
    }

    private CustomerMindFnoPaperCycleService.CycleResult runOrAbstain(Due due) {
        Instant now=clock.instant();
        try {
            boolean ready=jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM mind_fno_paper_automation w
                  JOIN customer_trading_room r
                    ON r.id=w.room_id AND r.user_id=w.user_id
                  WHERE w.room_id=:room AND w.user_id=:owner AND w.enabled=TRUE
                    AND r.mode='PAPER' AND r.status='PAPER_FUNDED' AND r.archived_at IS NULL
                    AND r.market_scope='FNO' AND r.focus IN ('INTRADAY','SWING')
                    AND w.lease_until=:lease AND w.lease_until>NOW())
                """).param("owner",due.owner()).param("room",due.room())
                .param("lease",java.sql.Timestamp.from(due.leaseUntil())).query(Boolean.class).single();
            if(ready)return cycles.runOptedIn(due.owner(),due.room(),due.leaseUntil());
            return abstain(now,due.room(),"BLOCKED","ROOM_DISABLED_OR_NOT_ELIGIBLE");
        } catch(RuntimeException failure) {
            return abstain(now,due.room(),"UNKNOWN","CYCLE_OUTCOME_UNKNOWN");
        }
    }

    private static CustomerMindFnoPaperCycleService.CycleResult abstain(
            Instant at,UUID room,String status,String reason) {
        return new CustomerMindFnoPaperCycleService.CycleResult(
            "mind.fno-paper-cycle.v1",at,room,status,reason,"NONE",
            null,null,null,null,null,null,null,false);
    }
}
