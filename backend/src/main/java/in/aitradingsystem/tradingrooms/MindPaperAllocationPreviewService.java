package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.mind.MindPaperCapitalSnapshotService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.risk.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** MM-06.1/2 advisory batch for an explicitly owned intraday equity PAPER room.
 * Existing immediate-fill order service remains the only wallet debit authority.
 * No new reservation ledger, broker call, order, or automation is introduced.
 */
@Service
public class MindPaperAllocationPreviewService {
    private final MindPaperCapitalSnapshotService capital;
    private final JdbcClient jdbc;
    private final InstrumentMasterService instruments;
    private final RiskPolicyConfigRepository policies;
    private final PositionSizingService sizing;
    private final Clock clock;
    private final MarketLastTickStore ticks;
    public MindPaperAllocationPreviewService(MindPaperCapitalSnapshotService capital, JdbcClient jdbc,
            InstrumentMasterService instruments, RiskPolicyConfigRepository policies,
            PositionSizingService sizing, Clock clock, MarketLastTickStore ticks) {
        this.capital=capital;this.jdbc=jdbc;this.instruments=instruments;
        this.policies=policies;this.sizing=sizing;this.clock=clock;this.ticks=ticks;
    }
    public record Holding(long instrumentId, int quantity, long costPaise) {}
    public record Account(MindPaperCapitalSnapshotService.Snapshot wallet, Instant checkedAt,
            List<Holding> holdings, List<String> blockers, MindPaperExposureMarks.Report exposure) {
        public Account { holdings=List.copyOf(holdings); blockers=List.copyOf(blockers); }
        public Account(MindPaperCapitalSnapshotService.Snapshot wallet,Instant checkedAt,
                List<Holding> holdings,List<String> blockers){this(wallet,checkedAt,holdings,blockers,null);}
    }
    public record Allocation(long instrumentId, int quantity, long plannedDebitPaise, String reason) {}
    public record Preview(Account account, int policyVersion, List<Allocation> allocations,
            long unallocatedCashPaise) {
        public Preview { allocations=List.copyOf(allocations); }
        public boolean canAuthorizeCapital(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }

    /** Repeatable-read binds wallet and positions to one database snapshot.
     * Fresh marks supplement cost basis; stale marks fail closed.
     * Only the immediate-fill equity room is in scope; options and reserved
     * balances are blocked rather than assumed to have zero exposure.
     */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public Preview preview(UUID owner, UUID room, List<PositionSizeRequest> ordered) {
        if(ordered==null||ordered.size()>50)throw new IllegalArgumentException("Bounded ordered preview required");
        var requests=List.copyOf(ordered);
        var wallet=capital.observe(owner,room);
        var blockers=new ArrayList<String>();
        wallet.blockers().forEach(b->blockers.add(b.name()));
        Boolean eligible=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_trading_room
              WHERE id=:room AND user_id=:owner AND mode='PAPER'
                AND status='PAPER_FUNDED' AND focus='INTRADAY' AND market_scope='EQUITY')
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
        if(!Boolean.TRUE.equals(eligible))blockers.add("INTRADAY_EQUITY_ROOM_REQUIRED");
        Boolean halted=jdbc.sql("SELECT new_orders_halted FROM trading_control WHERE id=1")
                .query(Boolean.class).optional().orElse(true);
        if(halted)blockers.add("GLOBAL_ENTRY_HALTED");
        Boolean derivatives=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM customer_paper_fno_position
              WHERE room_id=:room AND user_id=:owner AND quantity>0)
            """).param("room",room).param("owner",owner).query(Boolean.class).single();
        if(!Boolean.FALSE.equals(derivatives))blockers.add("DERIVATIVE_EXPOSURE_UNSUPPORTED");
        if(wallet.reservedCashPaise()!=0)blockers.add("OUTSTANDING_RESERVATIONS_REQUIRE_RECONCILIATION");
        var holdings=jdbc.sql("""
            SELECT instrument_id,quantity,avg_cost_paise FROM customer_paper_manual_position
            WHERE room_id=:room AND user_id=:owner AND quantity>0
            ORDER BY instrument_id LIMIT 1001
            """).param("room",room).param("owner",owner)
            .query((rs,n)->new Holding(rs.getLong(1),rs.getInt(2),
                    Math.multiplyExact(rs.getLong(3),rs.getInt(2)))).list();
        if(holdings.size()>1000)blockers.add("POSITION_COVERAGE_LIMIT");
        var account=new Account(wallet,clock.instant(),holdings,blockers);
        if(!blockers.isEmpty())return new Preview(account,0,List.of(),wallet.availableCashPaise());
        var policy=policies.requireActive();
        var zone=java.time.ZoneId.of("Asia/Kolkata");
        var date=account.checkedAt().atZone(zone).toLocalDate();
        var start=java.sql.Timestamp.from(date.atStartOfDay(zone).toInstant());
        var end=java.sql.Timestamp.from(date.plusDays(1).atStartOfDay(zone).toInstant());
        var day=jdbc.sql("""
            SELECT COALESCE(SUM(pnl),0)::bigint AS pnl,COUNT(*) AS fills
            FROM (
              SELECT realized_pnl_delta_paise AS pnl FROM customer_paper_manual_order
              WHERE user_id=:owner AND room_id=:room AND created_at>=:start AND created_at<:end
              UNION ALL
              SELECT realized_pnl_delta_paise AS pnl FROM customer_paper_fno_order
              WHERE user_id=:owner AND room_id=:room AND created_at>=:start AND created_at<:end
            ) f
            """).param("owner",owner).param("room",room).param("start",start).param("end",end)
            .query((rs,n)->new DayRisk(rs.getLong(1),rs.getLong(2))).single();
        blockers.addAll(entryRiskBlockers(wallet.initialCashPaise(),day,policy));
        account=new Account(wallet,account.checkedAt(),holdings,blockers);
        if(!blockers.isEmpty())return new Preview(account,policy.version(),List.of(),wallet.availableCashPaise());
        var lots=new HashMap<Long,Integer>();
        for(var r:requests){
            if(r.tradingStyle()!=TradingStyle.INTRADAY)continue;
            var i=instruments.requireActiveInstrument(r.instrumentId());
            if(i!=null&&"NSE".equals(i.exchange())&&"NSE".equals(r.exchange())
                    &&i.tradingSymbol().equals(r.symbol())&&"EQ".equalsIgnoreCase(i.instrumentType())
                    &&i.lotSize()>0&&i.tickSize()!=null&&i.tickSize().signum()>0
                    &&r.entryPrice()!=null&&r.entryPrice().signum()>0
                    &&r.entryPrice().scale()<=4&&r.entryPrice().compareTo(new BigDecimal("1000000"))<=0
                    &&r.entryPrice().remainder(i.tickSize()).signum()==0)
                lots.put(r.instrumentId(),i.lotSize());
        }
        var marks=MindPaperExposureMarks.mark(holdings,
                ticks.lastFor(holdings.stream().map(Holding::instrumentId).toList()),
                account.checkedAt(),policy.marketStateMaxAgeSeconds());
        blockers.addAll(marks.blockers());
        account=new Account(wallet,account.checkedAt(),holdings,blockers,marks);
        return allocate(account,policy,sizing,requests,lots,
                (int)Math.max(0,policy.maxTradesPerDay()-day.fills()));
    }

    /** Ordered by the caller within a comparable research cohort. This is
     * a virtual budget plan, not a durable reservation. Reuse the current
     * position sizer, then cap by the actual cash-equity simulator's fee,
     * quantity and per-order limits. No illustrative risk defaults added.
     */
    static Preview allocate(Account a,RiskPolicySnapshot policy,PositionSizingService sizing,
            List<PositionSizeRequest> ordered,Map<Long,Integer> lots){
        return allocate(a,policy,sizing,ordered,lots,policy.maxTradesPerDay());
    }
    static Preview allocate(Account a,RiskPolicySnapshot policy,PositionSizingService sizing,
            List<PositionSizeRequest> ordered,Map<Long,Integer> lots,int remainingFills){
        long cash=a.wallet().availableCashPaise();
        if(!a.blockers().isEmpty())return new Preview(a,0,List.of(),cash);
        long base=Math.addExact(a.wallet().initialCashPaise(),Math.min(0L,a.wallet().realizedPnlPaise()));
        if(a.exposure()!=null){
            if(a.exposure().grossInr()==null||!a.exposure().blockers().isEmpty())
                return new Preview(a,policy.version(),List.of(),cash);
            for(var m:a.exposure().positions()){
                long loss=m.costInr().subtract(m.valueInr()).max(BigDecimal.ZERO)
                        .movePointRight(2).setScale(0,RoundingMode.CEILING).longValueExact();
                base=Math.subtractExact(base,loss);
            }
        }
        if(base<=0)return new Preview(a,policy.version(),List.of(),cash);
        var markedById=new HashMap<Long,Long>();
        if(a.exposure()!=null)for(var m:a.exposure().positions())
            markedById.put(m.instrumentId(),m.valueInr().movePointRight(2)
                    .setScale(0,RoundingMode.CEILING).longValueExact());
        long gross=0;
        var occupied=new HashSet<Long>();
        for(var h:a.holdings()){gross=Math.addExact(gross,Math.max(h.costPaise(),markedById.getOrDefault(h.instrumentId(),0L)));occupied.add(h.instrumentId());}
        var seen=new HashSet<Long>();
        var result=new ArrayList<Allocation>();
        for(var r:ordered){
            int qty=0; long debit=0; String reason="PLANNED_ONLY";
            Integer lot=lots.get(r.instrumentId());
            if(!seen.add(r.instrumentId()))reason="DUPLICATE_INSTRUMENT";
            else if(lot==null||lot<1||r.tradingStyle()!=TradingStyle.INTRADAY)reason="UNSUPPORTED_OR_INVALID_INSTRUMENT";
            else if(occupied.contains(r.instrumentId()))reason="EXISTING_POSITION";
            else if(remainingFills<=0)reason="DAILY_FILL_LIMIT";
            else if(occupied.size()>=policy.maxOpenPositions())reason="POSITION_LIMIT";
            else {
                try {
                    var s=sizing.suggest(r,policy,new PortfolioRiskState(rupees(base),rupees(cash),
                            rupees(gross),BigDecimal.ZERO,lot));
                    int max=Math.min(10000,s.quantity());
                    long orderCap=Math.max(100000L,a.wallet().initialCashPaise()/5);
                    // Binary search the greatest lot fitting remaining cash and
                    // actual simulator fee, including the stop-distance risk budget.
                    int lo=0,hi=max/lot;
                    while(lo<hi){
                        int mid=lo+(hi-lo+1)/2;
                        int units=mid*lot;
                        long notional=CustomerPaperOrderService.toPaise(r.entryPrice().multiply(BigDecimal.valueOf(units)));
                        long fee=CustomerPaperOrderService.simulatedFees(notional);
                        long total=Math.addExact(notional,fee);
                        BigDecimal risk=s.riskPerShare().multiply(BigDecimal.valueOf(units))
                                .add(rupees(fee)).add(s.estimatedFee().multiply(BigDecimal.valueOf(units))
                                        .divide(BigDecimal.valueOf(Math.max(1,s.quantity())),8,RoundingMode.CEILING));
                        if(notional>0&&notional<=orderCap&&total<=cash&&risk.compareTo(s.riskBudgetAmount())<=0)lo=mid;
                        else hi=mid-1;
                    }
                    qty=lo*lot;
                    if(qty>0){
                        long notional=CustomerPaperOrderService.toPaise(r.entryPrice().multiply(BigDecimal.valueOf(qty)));
                        debit=Math.addExact(notional,CustomerPaperOrderService.simulatedFees(notional));
                        long nextCash=Math.subtractExact(cash,debit), nextGross=Math.addExact(gross,debit);
                        cash=nextCash;gross=nextGross;occupied.add(r.instrumentId());remainingFills--;
                    }else reason="RISK_OR_CASH_LIMIT";
                }catch(IllegalArgumentException|ArithmeticException ex){reason="INVALID_SETUP_OR_ARITHMETIC";qty=0;debit=0;}
            }
            result.add(new Allocation(r.instrumentId(),qty,debit,reason));
        }
        return new Preview(a,policy.version(),result,cash);
    }
    record DayRisk(long realizedPnlPaise,long fills){}
    /** Realized session loss and actual fill count; not mark-to-market drawdown. */
    static List<String> entryRiskBlockers(long initialCash,DayRisk day,RiskPolicySnapshot policy){
        var reasons=new ArrayList<String>();
        if(initialCash<=0||day==null||day.fills()<0||policy.maxDailyDrawdownPercent()==null
                ||policy.maxDailyDrawdownPercent().signum()<=0||policy.maxTradesPerDay()<1)
            return List.of("DAILY_RISK_STATE_UNAVAILABLE");
        var lossLimit=BigDecimal.valueOf(initialCash).multiply(policy.maxDailyDrawdownPercent())
                .divide(BigDecimal.valueOf(100));
        if(BigDecimal.valueOf(day.realizedPnlPaise()).negate().compareTo(lossLimit)>=0)
            reasons.add("DAILY_REALIZED_LOSS_LIMIT");
        if(day.fills()>=policy.maxTradesPerDay())reasons.add("DAILY_FILL_LIMIT");
        return List.copyOf(reasons);
    }
    private static BigDecimal rupees(long paise){return BigDecimal.valueOf(paise,2);}
}
