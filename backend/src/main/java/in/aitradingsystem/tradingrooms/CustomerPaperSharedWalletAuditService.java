package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Independent, read-only shared PAPER wallet cash/P&L audit. Both cash-equity
 * and F&O fills debit the same wallet. This audit does not validate instrument
 * holdings, fresh quotes, source rights or broker execution.
 */
@Service
public class CustomerPaperSharedWalletAuditService {
    private static final int MAX_ROWS=5000;
    public record Audit(String status, String scope, Instant checkedAt,
            int equityFills, int optionFills, int initialAllocations,
            Long expectedCashPaise, Long recordedCashPaise,
            Long expectedRealizedPnlPaise, Long recordedRealizedPnlPaise,
            boolean cashAndRealizedPnlReconciled, boolean positionsReconciled,
            boolean marketDataVerified, boolean providerRightsVerified,
            boolean tradingApproved, List<String> blockerCodes) {}

    private record Wallet(long initial, long cash, long reserved, long realized,long debt,boolean halted) {}
    private record Allocation(String kind, long delta, long cashAfter) {}
    private record Fill(String side, long notional, long fees, long realized, boolean option) {}

    private final JdbcClient jdbc;

    public CustomerPaperSharedWalletAuditService(JdbcClient jdbc) {
        this.jdbc=jdbc;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Audit inspect(UUID owner, UUID room) {
        if(owner==null||room==null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Customer required");
        Wallet wallet=jdbc.sql("""
            SELECT a.initial_cash_paise,a.available_cash_paise,
                   a.reserved_cash_paise,a.realized_pnl_paise,a.option_debt_paise,a.halted
            FROM customer_paper_account a
            JOIN customer_trading_room r ON r.id=a.room_id AND r.user_id=a.user_id
            WHERE a.room_id=:room AND a.user_id=:owner
              AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
            """).param("room",room).param("owner",owner)
            .query((rs,n)->new Wallet(rs.getLong("initial_cash_paise"),
                    rs.getLong("available_cash_paise"),
                    rs.getLong("reserved_cash_paise"),rs.getLong("realized_pnl_paise"),rs.getLong("option_debt_paise"),rs.getBoolean("halted")))
            .optional().orElseThrow(()->new ResponseStatusException(
                    HttpStatus.NOT_FOUND,"Funded PAPER Room not found"));

        List<Allocation> events=jdbc.sql("""
            SELECT event_kind,cash_delta_paise,cash_after_paise
            FROM customer_paper_cash_event
            WHERE user_id=:owner AND room_id=:room
            ORDER BY created_at,id LIMIT :limit
            """).param("owner",owner).param("room",room).param("limit",MAX_ROWS+1)
            .query((rs,n)->new Allocation(rs.getString("event_kind"),
                    rs.getLong("cash_delta_paise"),rs.getLong("cash_after_paise")))
            .list();
        List<Fill> equity=jdbc.sql("""
            SELECT side,notional_paise,fees_paise,realized_pnl_delta_paise
            FROM customer_paper_manual_order
            WHERE user_id=:owner AND room_id=:room
            ORDER BY created_at,id LIMIT :limit
            """).param("owner",owner).param("room",room).param("limit",MAX_ROWS+1)
            .query((rs,n)->new Fill(rs.getString("side"),rs.getLong("notional_paise"),
                    rs.getLong("fees_paise"),rs.getLong("realized_pnl_delta_paise"),false))
            .list();
        List<Fill> options=jdbc.sql("""
            SELECT side,notional_paise,estimated_fees_paise,realized_pnl_delta_paise
            FROM customer_paper_fno_order
            WHERE user_id=:owner AND room_id=:room
            ORDER BY created_at,id LIMIT :limit
            """).param("owner",owner).param("room",room).param("limit",MAX_ROWS+1)
            .query((rs,n)->new Fill(rs.getString("side"),rs.getLong("notional_paise"),
                    rs.getLong("estimated_fees_paise"),rs.getLong("realized_pnl_delta_paise"),true))
            .list();

        LinkedHashSet<String> issues=new LinkedHashSet<>();
        if(events.size()!=1 || events.size()>MAX_ROWS)
            issues.add("INITIAL_ALLOCATION_COUNT_NOT_ONE");
        if(equity.size()>MAX_ROWS || options.size()>MAX_ROWS)
            issues.add("AUDIT_ROW_LIMIT");
        Long activeReservations=jdbc.sql("""
            SELECT COALESCE(SUM(amount_paise),0)::bigint FROM mind_paper_cash_reservation
            WHERE room_id=:room AND user_id=:owner AND released_at IS NULL
            """).param("room",room).param("owner",owner).query(Long.class).single();
        if(activeReservations==null||activeReservations!=wallet.reserved())
            issues.add("RESERVATION_LEDGER_MISMATCH");
        Long expectedCash=null, expectedRealized=null;
        if(!issues.contains("AUDIT_ROW_LIMIT")&&events.size()==1) {
            Allocation initial=events.getFirst();
            if(!"INITIAL_PAPER_ALLOCATION".equals(initial.kind())
                    || initial.delta()!=wallet.initial()
                    || initial.cashAfter()!=wallet.initial())
                issues.add("INITIAL_ALLOCATION_MISMATCH");
            if(!issues.contains("INITIAL_ALLOCATION_MISMATCH")) {
                try {
                    long credits=jdbc.sql("""
                        SELECT COALESCE(SUM(amount_paise),0)::bigint FROM mind_paper_simulation_credit
                        WHERE room_id=:room AND user_id=:owner
                        """).param("room",room).param("owner",owner).query(Long.class).single();
                    long cash=Math.addExact(initial.delta(),credits),realized=0;
                    List<Fill> all=new ArrayList<>(equity.size()+options.size());
                    all.addAll(equity);
                    all.addAll(options);
                    for(Fill fill:all) {
                        if(fill.notional()<=0 || fill.fees()<=0
                                || (!"BUY".equals(fill.side())&&!"SELL".equals(fill.side()))) {
                            issues.add("INVALID_FILL_CASH_FIELDS");
                            continue;
                        }
                        long expectedFee=fill.option()
                                ?Math.max(1,Math.addExact(fill.notional(),1999)/2000)
                                :CustomerPaperOrderService.simulatedFees(fill.notional());
                        if(fill.fees()!=expectedFee)
                            issues.add("ORDER_FEE_MISMATCH");
                        if("BUY".equals(fill.side())&&fill.realized()!=0)
                            issues.add("BUY_WITH_REALIZED_PNL");
                        long flow="BUY".equals(fill.side())
                                ?-Math.addExact(fill.notional(),fill.fees())
                                :Math.subtractExact(fill.notional(),fill.fees());
                        cash=Math.addExact(cash,flow);
                        realized=Math.addExact(realized,fill.realized());
                    }
                    // Baskets lock their maximum-loss capital outside the legacy reservation ledger.
                    // Verify entry/exit arithmetic independently from every persisted leg.
                    var basketRows=jdbc.sql("""
                        SELECT b.id,b.locked_paise,b.closed_at,b.entry_flow_paise,b.entry_fees_paise,
                               b.exit_flow_paise,b.exit_fees_paise,b.realized_pnl_paise,
                               COALESCE(SUM(-SIGN(l.signed_quantity) * ROUND(l.entry_price*100*abs(l.signed_quantity))) FILTER (WHERE l.opened_by_adjustment IS NULL),0)::bigint AS entry_flow,
                               COALESCE(SUM(SIGN(l.signed_quantity) * ROUND(l.exit_price*100*abs(l.signed_quantity))) FILTER (WHERE l.closed_by_adjustment IS NULL),0)::bigint AS exit_flow,
                               COUNT(l.instrument_key) FILTER (WHERE l.opened_by_adjustment IS NULL) AS leg_count,COUNT(l.exit_price) AS exit_count,
                               COALESCE(SUM(CASE WHEN l.instrument_key IS NOT NULL THEN GREATEST(1,CEIL(ROUND(l.entry_price*100*abs(l.signed_quantity))/2000)) END) FILTER (WHERE l.opened_by_adjustment IS NULL),0)::bigint AS entry_fee,
                               COALESCE(SUM(CASE WHEN ROUND(l.exit_price*100*abs(l.signed_quantity)) > 0 THEN GREATEST(1,CEIL(ROUND(l.exit_price*100*abs(l.signed_quantity))/2000)) END) FILTER (WHERE l.closed_by_adjustment IS NULL),0)::bigint AS exit_fee,
                               COALESCE(SUM(ROUND(l.entry_price*100*abs(l.signed_quantity))) FILTER (WHERE l.opened_by_adjustment IS NULL AND l.signed_quantity>0),0)::bigint AS entry_bought,
                               COALESCE(SUM(ROUND(l.entry_price*100*abs(l.signed_quantity))) FILTER (WHERE l.opened_by_adjustment IS NULL AND l.signed_quantity<0),0)::bigint AS entry_sold,
                               COUNT(*) FILTER (WHERE l.exit_price IS NOT NULL AND l.closed_by_adjustment IS NULL AND l.settlement_expiry IS NULL) AS exit_orders,
                               COALESCE(SUM(ROUND(l.exit_price*100*abs(l.signed_quantity))) FILTER (WHERE l.exit_price IS NOT NULL AND l.closed_by_adjustment IS NULL AND l.settlement_expiry IS NULL AND l.signed_quantity<0),0)::bigint AS exit_bought,
                               COALESCE(SUM(ROUND(l.exit_price*100*abs(l.signed_quantity))) FILTER (WHERE l.exit_price IS NOT NULL AND l.closed_by_adjustment IS NULL AND l.settlement_expiry IS NULL AND l.signed_quantity>0),0)::bigint AS exit_sold,
                               COALESCE(SUM(GREATEST(1,ROUND(ROUND(l.exit_price*100*abs(l.signed_quantity))*0.0015))) FILTER (WHERE l.settlement_expiry IS NOT NULL AND l.closed_by_adjustment IS NULL AND l.signed_quantity>0 AND ROUND(l.exit_price*100*abs(l.signed_quantity))>0),0)::bigint AS exercise_stt,
                               b.adjustment_flow_paise,b.adjustment_fees_paise,COUNT(l.instrument_key) AS all_leg_count,
                               COUNT(l.instrument_key) FILTER (WHERE l.exit_price IS NULL) AS open_leg_count,
                               COALESCE(SUM(CASE WHEN l.opened_by_adjustment IS NOT NULL THEN -SIGN(l.signed_quantity) * ROUND(l.entry_price*100*abs(l.signed_quantity)) ELSE 0 END
                                 + CASE WHEN l.closed_by_adjustment IS NOT NULL THEN SIGN(l.signed_quantity) * ROUND(l.exit_price*100*abs(l.signed_quantity)) ELSE 0 END),0)::bigint AS adjustment_flow,
                               (SELECT COALESCE(SUM(a.fees_paise),0) FROM mind_option_paper_basket_adjustment a WHERE a.basket_id=b.id)::bigint AS adjustment_receipt_fees,
                               (SELECT COALESCE(SUM(a.flow_paise),0) FROM mind_option_paper_basket_adjustment a WHERE a.basket_id=b.id)::bigint AS adjustment_receipt_flow,
                               COUNT(*) FILTER (WHERE l.exit_price IS NOT NULL AND (
                                  (l.settlement_expiry IS NULL AND (l.exit_price<=0 OR l.exit_exchange_at IS NULL OR l.exit_observed_at IS NULL))
                                  OR (l.settlement_expiry IS NOT NULL AND (l.exit_exchange_at IS NOT NULL OR l.exit_observed_at IS NOT NULL
                                      OR s.underlying_price IS NULL OR l.exit_price<>GREATEST(0,CASE WHEN l.option_type='CE' THEN s.underlying_price-l.strike ELSE l.strike-s.underlying_price END))))) AS bad_exit,
                               COUNT(*) FILTER (WHERE l.expiry<b.expiry OR (l.expiry<>b.expiry AND b.margin_required_paise IS NULL)) AS bad_expiry,
                               CASE WHEN b.margin_required_paise IS NOT NULL AND (b.locked_paise<b.margin_required_paise OR b.margin_observed_at IS NULL) THEN 1 ELSE 0 END AS bad_margin
                        FROM mind_option_paper_basket b LEFT JOIN mind_option_paper_basket_leg l ON l.basket_id=b.id
                        LEFT JOIN mind_option_nifty_settlement s ON s.underlying_key=b.underlying_key AND s.expiry=l.settlement_expiry
                        WHERE b.room_id=:room AND b.user_id=:owner GROUP BY b.id
                        ORDER BY b.id LIMIT :limit
                        """).param("room",room).param("owner",owner).param("limit",MAX_ROWS+1)
                        .query((rs,n)->new long[]{rs.getLong("locked_paise"),rs.getTimestamp("closed_at")==null?0:1,
                            rs.getLong("entry_flow_paise"),rs.getLong("entry_fees_paise"),rs.getLong("exit_flow_paise"),rs.getLong("exit_fees_paise"),
                            rs.getLong("realized_pnl_paise"),rs.getLong("entry_flow"),rs.getLong("exit_flow"),rs.getLong("leg_count"),rs.getLong("exit_count"),rs.getLong("entry_fee"),rs.getLong("exit_fee"),rs.getLong("bad_exit"),rs.getLong("bad_expiry"),rs.getLong("bad_margin"),
                            rs.getLong("adjustment_flow_paise"),rs.getLong("adjustment_fees_paise"),rs.getLong("all_leg_count"),rs.getLong("open_leg_count"),
                            rs.getLong("adjustment_flow"),rs.getLong("adjustment_receipt_fees"),rs.getLong("adjustment_receipt_flow"),
                            rs.getLong("entry_bought"),rs.getLong("entry_sold"),rs.getLong("exit_orders"),rs.getLong("exit_bought"),rs.getLong("exit_sold"),rs.getLong("exercise_stt")}).list();
                    if(basketRows.size()>MAX_ROWS) issues.add("AUDIT_ROW_LIMIT");
                    for(var b:basketRows){
                        // Baskets from before 24 Dec 2026 carry a flat 0.05% estimate (b[11], b[12]); later ones the
                        // published broker and exchange charges, recomputed here from the stored legs.
                        long entryCharges=FnoBasketPayoff.CHARGES.total(b[9],b[23],b[24]);
                        long exitCharges=(b[25]==0?0:FnoBasketPayoff.CHARGES.total(b[25],b[26],b[27]))+b[28];
                        // b[9]: legs opened at entry; b[18]: all legs including adjustment legs; b[19]: still-open legs.
                        if(b[14]!=0||b[15]!=0||b[2]!=b[7]||b[9]<1||b[9]>4||b[19]>4||b[3]<=0||b[3]!=b[11]&&b[3]!=entryCharges
                            ||b[1]==0&&b[10]!=b[18]-b[19]||b[1]==1&&(b[10]!=b[18]||b[19]!=0))issues.add("BASKET_LEG_LEDGER_MISMATCH");
                        // Adjustment receipts must equal both the basket totals and the leg-derived cash flow.
                        if(b[16]!=b[20]||b[16]!=b[22]||b[17]!=b[21]||b[17]<0)issues.add("BASKET_ADJUSTMENT_LEDGER_MISMATCH");
                        if(b[1]==0)cash=Math.subtractExact(cash,b[0]);
                        else {
                            long net=Math.subtractExact(Math.addExact(Math.addExact(b[2],b[4]),b[16]),Math.addExact(Math.addExact(b[3],b[5]),b[17]));
                            if(b[4]!=b[8]||b[5]!=b[12]&&b[5]!=exitCharges||net!=b[6]||b[13]!=0)issues.add("BASKET_REALIZED_PNL_MISMATCH");
                            cash=Math.addExact(cash,net);realized=Math.addExact(realized,net);
                        }
                    }
                    long expectedNet=Math.subtractExact(cash,wallet.reserved());
                    expectedCash=Math.max(0,expectedNet);
                    expectedRealized=realized;
                    if(wallet.debt()>0&&!wallet.halted())issues.add("OPTION_DEBT_NOT_HALTED");
                    if(expectedNet!=Math.subtractExact(wallet.cash(),wallet.debt()))
                        issues.add("SHARED_WALLET_CASH_MISMATCH");
                    if(realized!=wallet.realized())
                        issues.add("SHARED_WALLET_REALIZED_PNL_MISMATCH");
                } catch(ArithmeticException ex) {
                    issues.add("WALLET_ARITHMETIC_OVERFLOW");
                }
            }
        }
        String status=issues.isEmpty()?"CASH_AND_REALIZED_PNL_MATCHED"
                :issues.contains("AUDIT_ROW_LIMIT")?"INCOMPLETE":"INCONSISTENT";
        return new Audit(status,"CASH_AND_REALIZED_PNL_ONLY",Instant.now(),
                Math.min(equity.size(),MAX_ROWS),Math.min(options.size(),MAX_ROWS),
                Math.min(events.size(),MAX_ROWS),expectedCash,wallet.cash(),
                expectedRealized,wallet.realized(),issues.isEmpty(),
                false,false,false,false,List.copyOf(issues));
    }
}
