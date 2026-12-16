package in.aitradingsystem.api;

import in.aitradingsystem.tradingrooms.MindOwnerCapitalRiskService;
import in.aitradingsystem.tradingrooms.MindPaperLifecycleEvidenceService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Bounded owner-only snapshot of actual automatic PAPER evidence. No broker
 * requests, new orders, policy approvals or trading-mode mutations. */
@RestController
@RequestMapping("/api/customer/mind/v1")
public class CustomerMindPaperRuntimeEvidenceController {
    private final JdbcTemplate jdbc;
    private final MindOwnerCapitalRiskService risk;
    private final MindPaperLifecycleEvidenceService lifecycle;
    private final CustomerIdentityStore identities;
    private final Clock clock;
    private final String ownerSubject;
    public CustomerMindPaperRuntimeEvidenceController(JdbcTemplate jdbc,MindOwnerCapitalRiskService risk,
            MindPaperLifecycleEvidenceService lifecycle,CustomerIdentityStore identities,Clock clock,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject){
        this.jdbc=jdbc;this.risk=risk;this.lifecycle=lifecycle;this.identities=identities;
        this.clock=clock;this.ownerSubject=ownerSubject;
    }
    public record Room(UUID roomId,String name,boolean paused,long availablePaise,long reservedPaise,
            long totalTrades,long openTrades,long closedTrades){}
    public record Snapshot(String contractVersion,Instant asOf,boolean liveMoney,boolean orderDispatchAuthorized,
            List<Room> rooms,boolean roomsTruncated,MindOwnerCapitalRiskService.Report risk,
            UUID selectedRoomId,MindPaperLifecycleEvidenceService.Report lifecycle){
        public Snapshot{rooms=List.copyOf(rooms);}
    }
    @GetMapping("/paper-runtime-evidence")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
    public ResponseEntity<Snapshot> evidence(Authentication auth,
            @RequestParam(name="roomId",required=false) UUID roomId){
        UUID owner=owner(auth);
        var rooms=jdbc.query("""
            SELECT r.id,r.name,w.halted,w.available_cash_paise,w.reserved_cash_paise,
                COUNT(t.signal_id),COUNT(t.signal_id) FILTER(WHERE t.exit_order_id IS NULL),
                COUNT(t.exit_order_id)
            FROM customer_trading_room r JOIN customer_paper_account w
                ON w.room_id=r.id AND w.user_id=r.user_id
            LEFT JOIN mind_live_paper_trade t ON t.user_id=r.user_id AND t.room_id=r.id
            WHERE r.user_id=? AND r.mode='PAPER' AND r.status='PAPER_FUNDED'
            GROUP BY r.id,r.name,w.halted,w.available_cash_paise,w.reserved_cash_paise
            ORDER BY r.id LIMIT 101
            """,(rs,n)->new Room(rs.getObject(1,UUID.class),rs.getString(2),rs.getBoolean(3),
                    rs.getLong(4),rs.getLong(5),rs.getLong(6),rs.getLong(7),rs.getLong(8)),owner);
        boolean truncated=rooms.size()>100;
        var bounded=List.copyOf(rooms.subList(0,Math.min(100,rooms.size())));
        if(roomId!=null&&bounded.stream().noneMatch(r->r.roomId().equals(roomId)))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Funded PAPER room unavailable");
        var report=risk.inspect(owner);
        var receipts=roomId==null?null:lifecycle.inspect(owner,roomId,20);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Snapshot(
                "mind.paper-runtime-evidence.v1",clock.instant(),false,false,bounded,truncated,report,roomId,receipts));
    }
    private UUID owner(Authentication auth){
        if(ownerSubject.isBlank()||!(auth instanceof JwtAuthenticationToken jwt)
                ||!ownerSubject.equals(jwt.getToken().getSubject())||jwt.getToken().getIssuer()==null
                ||jwt.getAuthorities().stream().noneMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required");
        return identities.find("cognito",jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject())
            .filter(a->"ACTIVE".equals(a.status())&&"CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner access required"));
    }
}
