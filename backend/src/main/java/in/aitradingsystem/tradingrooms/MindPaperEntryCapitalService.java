package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.risk.PositionSizeRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Internal PAPER bridge adapter. The enclosing transaction must already
 * hold the execution and wallet locks and verify the exact research contract.
 * No controller or independent worker invokes this service.
 */
@Service
public class MindPaperEntryCapitalService {
    private final MindPaperAllocationPreviewService allocation;
    private final MindPaperCashReservationService reservations;
    private final CustomerPaperOrderService orders;
    private final Clock clock;
    private final MindOwnerCapitalRiskService ownerRisk;
    public MindPaperEntryCapitalService(MindPaperAllocationPreviewService allocation,
            MindPaperCashReservationService reservations,CustomerPaperOrderService orders,Clock clock,
            MindOwnerCapitalRiskService ownerRisk){
        this.allocation=allocation;this.reservations=reservations;this.orders=orders;this.clock=clock;this.ownerRisk=ownerRisk;
    }

    /** Keep the existing bridge's conservative quantity ceiling as an additional
     * cap. A failed fill must propagate out of the enclosing transaction so
     * both the hold and order roll back. No fallback to an unreserved buy.
     */
    @Transactional(propagation=Propagation.MANDATORY)
    public Optional<CustomerPaperOrderService.Receipt> reserveAndFill(UUID owner,UUID room,UUID signal,
            PositionSizeRequest setup,int existingQuantityCap,int lotSize,Instant signalExpiry){
        if(owner==null||room==null||signal==null||setup==null||signalExpiry==null
                ||existingQuantityCap<=0||lotSize<=0)return Optional.empty();
        Instant now=clock.instant();
        if(!now.isBefore(signalExpiry))return Optional.empty();
        var plan=allocation.preview(owner,room,List.of(setup));
        if(plan==null||plan.account()==null||!plan.account().blockers().isEmpty()
                ||plan.policyVersion()<1||plan.allocations().size()!=1)return Optional.empty();
        var wallet=plan.account().wallet();
        var scope=wallet.scope();
        if(!owner.toString().equals(scope.ownerSubject())||!room.toString().equals(scope.accountId())
                ||scope.mode()!=in.aitradingsystem.mind.MindResearchSelection.Mode.PAPER
                ||!wallet.blockers().isEmpty())return Optional.empty();
        var line=plan.allocations().getFirst();
        if(line.instrumentId()!=setup.instrumentId()||!"PLANNED_ONLY".equals(line.reason()))return Optional.empty();
        int qty=Math.min(existingQuantityCap,line.quantity());
        qty-=qty%lotSize;
        if(qty<1)return Optional.empty();
        BigDecimal limit=setup.entryPrice();
        long notional=CustomerPaperOrderService.toPaise(limit.multiply(BigDecimal.valueOf(qty)));
        long amount=Math.addExact(notional,CustomerPaperOrderService.simulatedFees(notional));
        if(notional<=0||amount>line.plannedDebitPaise()||amount>wallet.availableCashPaise())return Optional.empty();
        if(!ownerRisk.entryAllowed(owner,room,setup.instrumentId(),amount,plan.policyVersion()))return Optional.empty();
        Instant expiry=signalExpiry.isBefore(now.plusSeconds(60))?signalExpiry:now.plusSeconds(60);
        var hold=reservations.reserve(owner,room,signal,setup.instrumentId(),amount,wallet.ledgerVersion(),expiry);
        if(!hold.active())throw new IllegalStateException("Reservation already closed");
        return Optional.of(orders.submitReservedBuy(owner,room,signal,setup.instrumentId(),qty,limit));
    }

    /** Release only expired holds within the already authenticated owner room. */
    public int recoverExpired(UUID owner,UUID room){
        return reservations.releaseExpired(owner,room);
    }
}
