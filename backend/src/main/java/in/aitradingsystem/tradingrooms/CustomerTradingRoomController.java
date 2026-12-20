package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.user.CustomerIdentityStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Customer-owned room planning only. The mode records future PAPER or LIVE
 * intent, not consent to place orders or access a broker account.
 * All access is scoped to an ACTIVE application user resolved from the JWT.
 */
@RestController
@Validated
@RequestMapping("/api/customer/trading-rooms")
public class CustomerTradingRoomController {
    private final JdbcClient jdbc;
    private final CustomerIdentityStore identities;
    private final CustomerPaperWalletService paperWallets;

    public CustomerTradingRoomController(JdbcClient jdbc, CustomerIdentityStore identities,
                                         CustomerPaperWalletService paperWallets) {
        this.jdbc = jdbc;
        this.identities = identities;
        this.paperWallets = paperWallets;
    }

    public record RoomView(UUID id, String name, String focus, long plannedBudgetInr,
                           String riskPreference, String mode, String marketScope, String status, Instant createdAt, String mindEngine, Instant archivedAt) {
        public RoomView(UUID id,String name,String focus,long plannedBudgetInr,String riskPreference,String mode,String marketScope,String status,Instant createdAt){
            this(id,name,focus,plannedBudgetInr,riskPreference,mode,marketScope,status,createdAt,null,null);
        }
    }

    /** Internal accounting seed for a PAPER room's ledger. Never a limit: orders draw unlimited
     * simulation credit, and the app does not show it. */
    static final long PAPER_LEDGER_SEED_INR = 100_000;

    public record RenameRoomRequest(@NotBlank @Size(max = 80) String name) {}

    public record CreateRoomRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Pattern(regexp = "INTRADAY|SWING|LONG_TERM|HELP_ME_CHOOSE") String focus,
            @Min(1000) @Max(10000000) Long plannedBudgetInr, // LIVE only; PAPER has no budget
            @NotBlank @Pattern(regexp = "CAUTIOUS|BALANCED|AGGRESSIVE") String riskPreference,
            @NotBlank @Pattern(regexp = "PAPER|LIVE") String mode,
            @NotBlank @Pattern(regexp = "EQUITY|FNO") String marketScope) {
        // Internal equity-only callers select Equity explicitly; HTTP requests must supply a product.
        public CreateRoomRequest(String name, String focus, Long plannedBudgetInr,
                String riskPreference, String mode) {
            this(name, focus, plannedBudgetInr, riskPreference, mode, "EQUITY");
        }
    }

    @GetMapping
    public List<RoomView> list(org.springframework.security.core.Authentication authentication) {
        UUID owner = customer(authentication);
        return jdbc.sql("""
                SELECT id, name, focus, planned_budget_inr, risk_preference, mode, market_scope, status, created_at, mind_engine, archived_at
                FROM customer_trading_room WHERE user_id = :user
                ORDER BY (archived_at IS NOT NULL), created_at DESC, id DESC
                LIMIT 100
                """)
            .param("user", owner)
            .query((rs, i) -> map(rs))
            .list();
    }

    @GetMapping("/{roomId}")
    public RoomView get(@PathVariable UUID roomId,
                        org.springframework.security.core.Authentication authentication) {
        UUID owner = customer(authentication);
        return jdbc.sql("""
                SELECT id, name, focus, planned_budget_inr, risk_preference, mode, market_scope, status, created_at, mind_engine, archived_at
                FROM customer_trading_room WHERE id = :id AND user_id = :user
                """)
            .param("id", roomId).param("user", owner)
            .query((rs, i) -> map(rs))
            .optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found"));
    }

    public record DailySession(java.time.LocalDate date,long attempts,long entries,long exits,long investedPaise,long realizedPnlPaise) {}
    /** Historical activity grouped by exchange-local date. No hypothetical fills. */
    @GetMapping("/{roomId}/sessions")
    @Transactional(readOnly=true,timeout=10)
    public List<DailySession> sessions(@PathVariable UUID roomId,org.springframework.security.core.Authentication authentication){
        UUID owner=customer(authentication);
        var room=get(roomId,authentication);
        if(!"PAPER".equals(room.mode()))return List.of();
        return jdbc.sql("""
            WITH events AS (
              SELECT cycle_at AS at,1 AS attempts,0 AS entries,0 AS exits,0::bigint AS invested,0::bigint AS pnl
                FROM mind_option_forward_attempt WHERE user_id=:owner AND room_id=:room AND cycle_at>=NOW()-INTERVAL '90 days'
              UNION ALL SELECT created_at,0,1,0,locked_paise,0 FROM mind_option_paper_basket
                WHERE user_id=:owner AND room_id=:room AND created_at>=NOW()-INTERVAL '90 days'
              UNION ALL SELECT closed_at,0,0,1,0,realized_pnl_paise FROM mind_option_paper_basket
                WHERE user_id=:owner AND room_id=:room AND closed_at>=NOW()-INTERVAL '90 days'
              UNION ALL SELECT created_at,0,CASE WHEN side='BUY' THEN 1 ELSE 0 END,CASE WHEN side='SELL' THEN 1 ELSE 0 END,
                CASE WHEN side='BUY' THEN notional_paise ELSE 0 END,realized_pnl_delta_paise
                FROM customer_paper_manual_order WHERE user_id=:owner AND room_id=:room AND created_at>=NOW()-INTERVAL '90 days'
              UNION ALL SELECT created_at,0,CASE WHEN side='BUY' THEN 1 ELSE 0 END,CASE WHEN side='SELL' THEN 1 ELSE 0 END,
                CASE WHEN side='BUY' THEN notional_paise ELSE 0 END,realized_pnl_delta_paise
                FROM customer_paper_fno_order WHERE user_id=:owner AND room_id=:room AND created_at>=NOW()-INTERVAL '90 days'
            )
            SELECT (at AT TIME ZONE 'Asia/Kolkata')::date AS day,sum(attempts),sum(entries),sum(exits),sum(invested),sum(pnl)
            FROM events GROUP BY day ORDER BY day DESC LIMIT 90
            """).param("owner",owner).param("room",roomId).query((rs,n)->new DailySession(
                rs.getObject(1,java.time.LocalDate.class),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getLong(5),rs.getLong(6))).list();
    }

    @PostMapping
    @Transactional
    public ResponseEntity<RoomView> create(@Valid @RequestBody CreateRoomRequest request,
                                           org.springframework.security.core.Authentication authentication) {
        UUID owner = customer(authentication);
        String name = request.name().trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Room name is required");
        }
        String marketScope = request.marketScope();
        // Room scope is planning metadata, not LIVE order authorization.
        if (marketScope == null || !java.util.Set.of("EQUITY", "FNO").contains(marketScope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an explicit Equity or F&O room product");
        }
        // New plans require one of the five explicit products. Persisted ALL
        // and undecided legacy rooms remain readable with their original custody.
        var supportedFocus="FNO".equals(marketScope)?java.util.Set.of("INTRADAY","SWING")
            :java.util.Set.of("INTRADAY","SWING","LONG_TERM");
        if (request.focus()==null || !supportedFocus.contains(request.focus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select an explicit supported room horizon");
        }
        // PAPER rooms have no budget or wallet limit. A LIVE room's budget is a real-money safety limit.
        Long budget = request.plannedBudgetInr();
        if ("LIVE".equals(request.mode()) && budget == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A LIVE room needs a budget");
        }
        if ("PAPER".equals(request.mode()) && budget == null) budget = PAPER_LEDGER_SEED_INR;
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO customer_trading_room
                        (id, user_id, name, focus, planned_budget_inr, risk_preference, mode, market_scope, status)
                    VALUES (:id, :user, :name, :focus, :budget, :risk, :mode, :scope, 'DRAFT')
                    """)
                .param("id", id).param("user", owner).param("name", name)
                .param("focus", request.focus()).param("budget", budget)
                .param("risk", request.riskPreference()).param("mode", request.mode())
                .param("scope", marketScope).update();
        } catch (DataIntegrityViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A room with this name already exists or its settings are invalid");
        }
        // PAPER means virtual funds only. Activate and unpause the customer-owned
        // wallet in the same transaction as room creation so the user does not
        // need a second funding step. Never touch a LIVE room or broker account.
        if ("PAPER".equals(request.mode())) {
            paperWallets.activate(owner, id);
            paperWallets.setPaused(owner, id, false);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(get(id, authentication));
    }

    /**
     * Only a user-owned display label may change, in any room state.
     * The room ID is stable: Paper wallets, fills, positions, broker
     * preferences and audit records remain associated with that ID.
     */
    @PutMapping("/{roomId}/name")
    @Transactional
    public RoomView rename(@PathVariable UUID roomId,
                           @Valid @RequestBody RenameRoomRequest request,
                           org.springframework.security.core.Authentication authentication) {
        UUID owner = customer(authentication);
        String normalized = request.name().trim().replaceAll("\\s+", " ");
        if (normalized.isEmpty() || normalized.length() > 80 ||
                normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid room name");
        }
        try {
            int updated = jdbc.sql("""
                    UPDATE customer_trading_room
                       SET name = :name, updated_at = NOW()
                     WHERE id = :id AND user_id = :user AND archived_at IS NULL AND mind_engine IS NULL
                    """)
                .param("name", normalized)
                .param("id", roomId)
                .param("user", owner)
                .update();
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
            }
        } catch (DataIntegrityViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A room with this name already exists");
        }
        return get(roomId, authentication);
    }

    @DeleteMapping("/{roomId}")
    @Transactional
    public ResponseEntity<Void> delete(@PathVariable UUID roomId,
                                       org.springframework.security.core.Authentication authentication) {
        UUID owner = customer(authentication);
        // Lock the parent before checking child records; concurrent inserts with
        // a room foreign key must wait. Only an empty, owner-scoped draft may disappear.
        var state = jdbc.sql("""
                SELECT status FROM customer_trading_room
                WHERE id = :id AND user_id = :user AND mind_engine IS NULL AND archived_at IS NULL FOR UPDATE
                """).param("id",roomId).param("user",owner).query(String.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Room not found"));
        if (!"DRAFT".equals(state)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Only empty draft rooms can be deleted");
        }
        boolean configured = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM customer_live_room_broker WHERE room_id=:id)
                    OR EXISTS (SELECT 1 FROM customer_trading_room_thesis WHERE room_id=:id)
                """).param("id",roomId).query(Boolean.class).single();
        if(configured) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Room has saved configuration or notes");
        }
        try {
            int deleted=jdbc.sql("""
                DELETE FROM customer_trading_room
                WHERE id=:id AND user_id=:user AND status='DRAFT'
                """).param("id",roomId).param("user",owner).update();
            if(deleted!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Room changed");
        } catch(DataIntegrityViolationException custody) {
            // RESTRICT foreign keys are a final guard for order, wallet and
            // research custody; never delete those records to make a room disappear.
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Room has retained trading or research records");
        }
        return ResponseEntity.noContent().build();
    }

    private UUID customer(org.springframework.security.core.Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token)
                || !token.getAuthorities().stream().anyMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer session required");
        }
        return identities.find("cognito", token.getToken().getIssuer().toString(),
                token.getToken().getSubject())
            .filter(a -> "ACTIVE".equals(a.status()) && "CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer not linked"));
    }

    private static RoomView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RoomView(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            rs.getString("focus"),
            rs.getLong("planned_budget_inr"),
            rs.getString("risk_preference"),
            rs.getString("mode"),
            rs.getString("market_scope"),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant(), rs.getString("mind_engine"),
            rs.getTimestamp("archived_at")==null?null:rs.getTimestamp("archived_at").toInstant()
        );
    }
}
