package in.aitradingsystem.tradingrooms;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Internal PAPER cash hold lifecycle; not an order or execution authorization.
 * All wallet writers share the customer_paper_account row lock.
 * No expiry sweep is scheduled; callers explicitly reconcile expired holds.
 */
@Service
public class MindPaperCashReservationService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public MindPaperCashReservationService(JdbcTemplate jdbc, Clock clock){this.jdbc=jdbc;this.clock=clock;}
    public record Hold(UUID requestId,long instrumentId,long amountPaise,long sourceLedgerVersion,
                       Instant createdAt,Instant expiresAt,Instant releasedAt,String releaseReason){
        public boolean active(){return releasedAt==null;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    private record Wallet(long available,long reserved,long version,boolean halted){}
    private Wallet lock(UUID owner,UUID room){
        Objects.requireNonNull(owner);Objects.requireNonNull(room);
        return jdbc.query("""
            SELECT a.available_cash_paise,a.reserved_cash_paise,a.ledger_version,a.halted
            FROM customer_paper_account a JOIN customer_trading_room r
              ON r.id=a.room_id AND r.user_id=a.user_id
            WHERE a.user_id=? AND a.room_id=? AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
              AND r.focus='INTRADAY' AND r.market_scope='EQUITY'
            FOR UPDATE OF a
            """,(rs,n)->new Wallet(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getBoolean(4)),
            owner,room).stream().findFirst().orElseThrow(()->new IllegalStateException("Owned PAPER wallet unavailable"));
    }
    private List<Hold> find(UUID owner,UUID room,UUID request){
        return jdbc.query("""
            SELECT request_id,instrument_id,amount_paise,source_ledger_version,created_at,expires_at,released_at,release_reason
            FROM mind_paper_cash_reservation WHERE user_id=? AND room_id=? AND request_id=?
            """,(rs,n)->new Hold(rs.getObject(1,UUID.class),rs.getLong(2),rs.getLong(3),rs.getLong(4),
            rs.getTimestamp(5).toInstant(),rs.getTimestamp(6).toInstant(),
            rs.getTimestamp(7)==null?null:rs.getTimestamp(7).toInstant(),rs.getString(8)),owner,room,request);
    }
    private void requirePartition(UUID owner,UUID room,Wallet w){
        Long held=jdbc.queryForObject("""
            SELECT COALESCE(SUM(amount_paise),0)::bigint FROM mind_paper_cash_reservation
            WHERE user_id=? AND room_id=? AND released_at IS NULL
            """,Long.class,owner,room);
        if(held==null||held!=w.reserved())throw new IllegalStateException("Reservation ledger mismatch");
    }
    @Transactional
    public Hold reserve(UUID owner,UUID room,UUID request,long instrument,long amount,long expectedVersion,Instant expires){
        Objects.requireNonNull(request);Objects.requireNonNull(expires);
        if(instrument<1||amount<1||expectedVersion<1)throw new IllegalArgumentException("Invalid reservation");
        // Same lock order as existing Mind entry: global stop, then wallet.
        var stop=jdbc.query("SELECT new_orders_halted FROM trading_control WHERE id=1 FOR SHARE",(rs,n)->rs.getBoolean(1));
        Wallet w=lock(owner,room);
        requirePartition(owner,room,w);
        var prior=find(owner,room,request);
        if(!prior.isEmpty()){
            var h=prior.getFirst();
            if(h.instrumentId()!=instrument||h.amountPaise()!=amount||h.sourceLedgerVersion()!=expectedVersion
                    ||!h.expiresAt().equals(expires.truncatedTo(java.time.temporal.ChronoUnit.MICROS)))
                throw new IllegalStateException("Reservation idempotency conflict");
            return h;
        }
        Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        expires=expires.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if(!expires.isAfter(now)||expires.isAfter(now.plusSeconds(300)))
            throw new IllegalArgumentException("Reservation expiry must be within five minutes");
        if(!stop.equals(List.of(false))||w.halted()||w.version()!=expectedVersion||amount>w.available())
            throw new IllegalStateException("Reservation blocked by cash, wallet version or entry control");
        Boolean duplicate=jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM mind_paper_cash_reservation WHERE room_id=? AND user_id=?
                AND instrument_id=? AND released_at IS NULL)
            """,Boolean.class,room,owner,instrument);
        if(!Boolean.FALSE.equals(duplicate))throw new IllegalStateException("Instrument already reserved");
        int inserted=jdbc.update("""
            INSERT INTO mind_paper_cash_reservation(room_id,user_id,request_id,instrument_id,amount_paise,
                source_ledger_version,created_at,expires_at) VALUES (?,?,?,?,?,?,?,?)
            """,room,owner,request,instrument,amount,expectedVersion,Timestamp.from(now),Timestamp.from(expires));
        if(inserted!=1)throw new IllegalStateException("Reservation insert failed");
        change(owner,room,-amount,amount);
        return find(owner,room,request).getFirst();
    }
    @Transactional
    public Hold release(UUID owner,UUID room,UUID request){
        Objects.requireNonNull(request);
        Wallet w=lock(owner,room);requirePartition(owner,room,w);
        Hold h=find(owner,room,request).stream().findFirst()
                .orElseThrow(()->new IllegalStateException("Reservation unavailable"));
        if(!h.active())return h;
        Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if(now.isBefore(h.createdAt()))throw new IllegalStateException("Clock moved backwards");
        int changed=jdbc.update("""
            UPDATE mind_paper_cash_reservation SET released_at=?,release_reason=?
            WHERE room_id=? AND user_id=? AND request_id=? AND released_at IS NULL
            """,Timestamp.from(now),now.isBefore(h.expiresAt())?"RELEASED":"EXPIRED",room,owner,request);
        if(changed!=1)throw new IllegalStateException("Reservation release failed");
        change(owner,room,h.amountPaise(),-h.amountPaise());
        return find(owner,room,request).getFirst();
    }
    /** Explicit, bounded restart recovery for an owned room. Expired holds
     * remain reserved until this transaction releases them; no silent reuse. */
    @Transactional
    public int releaseExpired(UUID owner,UUID room){
        Wallet w=lock(owner,room);requirePartition(owner,room,w);
        var expired=jdbc.query("""
            SELECT request_id FROM mind_paper_cash_reservation
            WHERE user_id=? AND room_id=? AND released_at IS NULL AND expires_at<=?
            ORDER BY expires_at,request_id LIMIT 100
            """,(rs,n)->rs.getObject(1,UUID.class),owner,room,Timestamp.from(clock.instant()));
        for(UUID request:expired)release(owner,room,request);
        return expired.size();
    }
    private void change(UUID owner,UUID room,long availableDelta,long reservedDelta){
        int changed=jdbc.update("""
            UPDATE customer_paper_account SET available_cash_paise=available_cash_paise+?,
              reserved_cash_paise=reserved_cash_paise+?,ledger_version=ledger_version+1,updated_at=clock_timestamp()
            WHERE user_id=? AND room_id=?
            """,availableDelta,reservedDelta,owner,room);
        if(changed!=1)throw new IllegalStateException("Wallet update failed");
    }
}
