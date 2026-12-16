package in.aitradingsystem.mind;

import in.aitradingsystem.tradingrooms.CustomerPaperWalletService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** MM-06.1: owner/room scoped PAPER capital observation, not spend authorization.
 * Reuses the existing wallet and ledger version; never reads LIVE broker funds,
 * reserves money or invokes any order path.
 */
@Service
public final class MindPaperCapitalSnapshotService {
    private final CustomerPaperWalletService wallets;
    private final Clock clock;
    public MindPaperCapitalSnapshotService(CustomerPaperWalletService wallets, Clock clock) {
        this.wallets = wallets;
        this.clock = clock;
    }
    public enum Blocker { WALLET_PAUSED, NO_AVAILABLE_CASH, INVALID_LEDGER_OBSERVATION }
    public record Snapshot(MindResearchSelection.Scope scope, Instant observedAt,
            Instant ledgerUpdatedAt, long ledgerVersion, long initialCashPaise,
            long availableCashPaise, long reservedCashPaise, long realizedPnlPaise,
            List<Blocker> blockers) {
        public Snapshot { blockers = List.copyOf(blockers); }
        public boolean canAuthorizeCapital() { return false; }
        public boolean orderDispatchAuthorized() { return false; }
    }
    /** Caller must derive owner from authenticated context, not client-supplied identity.
     * Wallet service enforces persisted owner/room and PAPER funded status.
     * Read time is distinct from last ledger mutation; an idle wallet need not mutate.
     */
    public Snapshot observe(UUID owner, UUID room) {
        Objects.requireNonNull(owner, "Owner required");
        Objects.requireNonNull(room, "Room required");
        var w = wallets.get(owner, room);
        Instant observed = clock.instant();
        if (!room.equals(w.roomId()) || !"PAPER".equals(w.mode()) || !"PAPER_FUNDED".equals(w.roomStatus()))
            throw new IllegalStateException("Wallet scope mismatch");
        var blockers = new ArrayList<Blocker>();
        if (w.halted()) blockers.add(Blocker.WALLET_PAUSED);
        if (w.availableCashPaise() <= 0) blockers.add(Blocker.NO_AVAILABLE_CASH);
        if (w.updatedAt() == null || w.updatedAt().isAfter(observed) || w.ledgerVersion() < 0
                || w.initialCashPaise() <= 0 || w.availableCashPaise() < 0 || w.reservedCashPaise() < 0)
            blockers.add(Blocker.INVALID_LEDGER_OBSERVATION);
        var scope = new MindResearchSelection.Scope(owner.toString(), room.toString(),
                MindResearchSelection.Mode.PAPER);
        return new Snapshot(scope, observed, w.updatedAt(), w.ledgerVersion(),
                w.initialCashPaise(), w.availableCashPaise(), w.reservedCashPaise(),
                w.realizedPnlPaise(), blockers);
    }
}
