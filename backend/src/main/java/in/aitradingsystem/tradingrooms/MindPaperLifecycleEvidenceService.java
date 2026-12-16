package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read-only receipt evidence for the automatic cash-equity Mind PAPER bridge.
 * Do not mix manual cycles, historical replay, or LIVE broker fills into these counts.
 */
@Service
public class MindPaperLifecycleEvidenceService {
    private final JdbcTemplate jdbc;
    private final CustomerPaperSharedWalletAuditService walletAudit;
    private final Clock clock;
    public MindPaperLifecycleEvidenceService(JdbcTemplate jdbc,CustomerPaperSharedWalletAuditService walletAudit,Clock clock){
        this.jdbc=jdbc;this.walletAudit=walletAudit;this.clock=clock;
    }
    public record Receipt(UUID signalId,long instrumentId,int quantity,String state,
            UUID entryOrderId,UUID exitOrderId,Instant entryAt,Instant exitAt,String exitReason,
            BigDecimal entryPrice,BigDecimal exitPrice,Long simulatedFeesPaise,
            Long expectedSimulatorFeesPaise,Long realizedPnlPaise,List<String> blockers){
        public Receipt{blockers=List.copyOf(blockers);}
    }
    public record Report(Instant asOf,long totalTrades,long openTrades,long closedTrades,
            List<Receipt> receipts,boolean truncated,boolean walletCashAndPnlMatched){
        public Report{receipts=List.copyOf(receipts);}
        public boolean liveMoney(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public Report inspect(UUID owner,UUID room,int limit){
        if(owner==null||room==null||limit<1||limit>100)throw new IllegalArgumentException("Owner, room and bounded limit required");
        var audit=walletAudit.inspect(owner,room);
        var counts=jdbc.queryForObject("""
            SELECT count(*),count(*) FILTER(WHERE exit_order_id IS NULL)
            FROM mind_live_paper_trade WHERE user_id=? AND room_id=?
            """,(rs,n)->new long[]{rs.getLong(1),rs.getLong(2)},owner,room);
        var receipts=jdbc.query("""
            SELECT t.signal_id,t.instrument_id,t.quantity,t.entry_order_id,t.exit_order_id,
                   t.entry_at,t.exit_at,t.exit_reason,b.id,s.id,b.fill_price,s.fill_price,
                   b.notional_paise,b.fees_paise,s.notional_paise,s.fees_paise,s.realized_pnl_delta_paise
            FROM mind_live_paper_trade t
            LEFT JOIN customer_paper_manual_order b ON b.id=t.entry_order_id AND b.user_id=t.user_id
              AND b.room_id=t.room_id AND b.instrument_id=t.instrument_id AND b.side='BUY' AND b.quantity=t.quantity
            LEFT JOIN customer_paper_manual_order s ON s.id=t.exit_order_id AND s.user_id=t.user_id
              AND s.room_id=t.room_id AND s.instrument_id=t.instrument_id AND s.side='SELL' AND s.quantity=t.quantity
            WHERE t.user_id=? AND t.room_id=? ORDER BY t.entry_at DESC,t.signal_id LIMIT ?
            """,(rs,n)->{
            var blockers=new ArrayList<String>();
            UUID entry=rs.getObject(4,UUID.class),exit=rs.getObject(5,UUID.class);
            boolean buy=rs.getObject(9,UUID.class)!=null,sell=rs.getObject(10,UUID.class)!=null;
            if(!buy)blockers.add("ENTRY_RECEIPT_MISMATCH");
            if(exit!=null&&!sell)blockers.add("EXIT_RECEIPT_MISMATCH");
            Long fees=null,expected=null,pnl=null;
            if(buy&&(exit==null||sell)){
                long buyNotional=rs.getLong(13),buyFees=rs.getLong(14);
                fees=buyFees;expected=CustomerPaperOrderService.simulatedFees(buyNotional);
                if(sell){
                    long sellNotional=rs.getLong(15),sellFees=rs.getLong(16);
                    fees=Math.addExact(fees,sellFees);
                    expected=Math.addExact(expected,CustomerPaperOrderService.simulatedFees(sellNotional));
                    pnl=rs.getLong(17);
                    long cashDelta=Math.subtractExact(Math.subtractExact(sellNotional,sellFees),
                            Math.addExact(buyNotional,buyFees));
                    // The existing ledger rounds average cost to whole paise per share.
                    long expectedPnl=Math.subtractExact(Math.subtractExact(sellNotional,sellFees),
                            Math.multiplyExact(Math.addExact(buyNotional,buyFees)/rs.getInt(3),rs.getInt(3)));
                    if(pnl!=expectedPnl)blockers.add("REALIZED_PNL_MISMATCH");
                    if(Math.abs(Math.subtractExact(pnl,cashDelta))>=rs.getInt(3))blockers.add("CASH_PNL_ROUNDING_MISMATCH");
                }
                if(!fees.equals(expected))blockers.add("SIMULATOR_FEE_MISMATCH");
            }
            return new Receipt(rs.getObject(1,UUID.class),rs.getLong(2),rs.getInt(3),
                    exit==null?"OPEN":"CLOSED",entry,exit,rs.getTimestamp(6).toInstant(),
                    rs.getTimestamp(7)==null?null:rs.getTimestamp(7).toInstant(),rs.getString(8),
                    rs.getBigDecimal(11),rs.getBigDecimal(12),fees,expected,pnl,blockers);
        },owner,room,limit);
        return new Report(clock.instant(),counts[0],counts[1],counts[0]-counts[1],receipts,
                counts[0]>receipts.size(),audit.cashAndRealizedPnlReconciled());
    }
}
