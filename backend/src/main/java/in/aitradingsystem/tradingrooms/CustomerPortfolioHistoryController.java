package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.mind.MindPaperPortfolioService;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Explicit read-only financial observation capture. No order or wallet mutation.
 * No client-supplied price or balance is accepted. A day is observed only when
 * all required source values are available; there is no historical backfill.
 */
@RestController
@RequestMapping("/api/customer/portfolio/history")
public class CustomerPortfolioHistoryController {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Set<String> SCOPES = Set.of("PAPER", "ANGEL_ONE", "UPSTOX");
    private final CustomerIdentityStore identities;
    private final CustomerPortfolioReadController brokerReads;
    private final MindPaperPortfolioService paper;
    private final Optional<CustomerPaperFnoOrderService> fno;
    private final CustomerPaperWalletService wallets;
    private final JdbcClient jdbc;
    private final Clock clock;

    public CustomerPortfolioHistoryController(CustomerIdentityStore identities,
            CustomerPortfolioReadController brokerReads, MindPaperPortfolioService paper,
            Optional<CustomerPaperFnoOrderService> fno, CustomerPaperWalletService wallets,
            JdbcClient jdbc, Clock clock) {
        this.identities = identities;
        this.brokerReads = brokerReads;
        this.paper = paper;
        this.fno = fno;
        this.wallets = wallets;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Point(LocalDate date, Instant observedAt, BigDecimal valueInr) {}
    public record History(String scope, boolean captured, List<Point> points) {}

    @GetMapping
    public ResponseEntity<History> history(@RequestParam String scope, Authentication auth) {
        return response(customer(auth), scope, false);
    }

    @PostMapping
    public ResponseEntity<History> observe(@RequestParam String scope, Authentication auth) {
        UUID owner = customer(auth);
        validateScope(scope);
        BigDecimal value = null;
        Instant observedAt = clock.instant();
        if ("PAPER".equals(scope)) {
            value = paperValue(owner);
        } else {
            var read = brokerReads.records(scope, "HOLDINGS", auth).getBody();
            observedAt = clock.instant();
            if (read != null && !read.truncated() && read.fetchedAt() != null
                    && !read.fetchedAt().isAfter(observedAt.plusSeconds(5))
                    && Duration.between(read.fetchedAt(), observedAt).compareTo(Duration.ofMinutes(2)) <= 0) {
                value = completeBrokerValue(read.rows());
                observedAt = read.fetchedAt();
            }
        }
        if (value != null && value.signum() >= 0) {
            jdbc.sql("""
                    INSERT INTO customer_portfolio_observation
                      (user_id,scope,observation_date,observed_at,value_inr)
                    VALUES (:owner,:scope,:day,:stamp,:value)
                    ON CONFLICT (user_id,scope,observation_date) DO UPDATE
                    SET observed_at=EXCLUDED.observed_at,value_inr=EXCLUDED.value_inr
                    WHERE customer_portfolio_observation.observed_at <= EXCLUDED.observed_at
                    """).param("owner", owner).param("scope", scope)
                .param("day", observedAt.atZone(IST).toLocalDate())
                .param("stamp", observedAt.atOffset(ZoneOffset.UTC))
                .param("value", value.setScale(2, RoundingMode.HALF_UP)).update();
        }
        return response(owner, scope, value != null && value.signum() >= 0);
    }

    static BigDecimal completeBrokerValue(List<CustomerPortfolioReadController.HoldingRow> rows) {
        BigDecimal total = BigDecimal.ZERO;
        for (var row : rows) {
            if (row.marketValue() == null || row.marketValue().signum() < 0) return null;
            total = total.add(row.marketValue());
        }
        return total;
    }

    private BigDecimal paperValue(UUID owner) {
        var snapshot = paper.inspect(owner);
        if (snapshot.fundedRooms() == 0 || snapshot.fundedRooms() >= 50
                || snapshot.marketValuePaise() == null || snapshot.staleOrMissingMarks() != 0) return null;
        // The equity service caps inventory at 300 per room; never record a
        // supposedly complete value if the source may have truncated inventory.
        if (snapshot.rooms().stream().anyMatch(room -> room.openPositions() >= 300)) return null;
        Instant now = clock.instant();
        for (var position : snapshot.positions()) {
            if (position.markAt() == null || position.markAt().isAfter(now)
                    || Duration.between(position.markAt(), now).compareTo(Duration.ofSeconds(15)) > 0) return null;
        }
        long total = Math.addExact(snapshot.availableCashPaise(), snapshot.marketValuePaise());
        for (var room : snapshot.rooms()) {
            var wallet = wallets.get(owner, room.roomId());
            if (wallet.availableCashPaise() != room.availableCashPaise()
                    || wallet.realizedPnlPaise() != room.realizedPnlPaise()) return null;
            total = Math.addExact(total, wallet.reservedCashPaise());
            String scope = jdbc.sql("""
                    SELECT market_scope FROM customer_trading_room
                    WHERE id=:room AND user_id=:owner AND mode='PAPER' AND status='PAPER_FUNDED'
                    """).param("room", room.roomId()).param("owner", owner)
                .query(String.class).single();
            if (!"EQUITY".equals(scope)) {
                if (fno.isEmpty()) return null;
                var positions = fno.get().positions(owner, room.roomId());
                if (positions.size() >= 100) return null;
                for (var pos : positions) {
                    if (!pos.priceFresh() || pos.indicativeUnrealizedPnlPaise() == null) return null;
                    total = Math.addExact(total, Math.addExact(pos.costBasisPaise(),
                        pos.indicativeUnrealizedPnlPaise()));
                }
            }
        }
        return total < 0 ? null : BigDecimal.valueOf(total, 2);
    }

    private ResponseEntity<History> response(UUID owner, String scope, boolean captured) {
        validateScope(scope);
        List<Point> points = new ArrayList<>(jdbc.sql("""
                SELECT observation_date,observed_at,value_inr
                FROM customer_portfolio_observation WHERE user_id=:owner AND scope=:scope
                ORDER BY observation_date DESC LIMIT 90
                """).param("owner", owner).param("scope", scope)
            .query((rs, n) -> new Point(rs.getObject("observation_date", LocalDate.class),
                rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                rs.getBigDecimal("value_inr"))).list());
        Collections.reverse(points);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new History(scope, captured, List.copyOf(points)));
    }

    private static void validateScope(String scope) {
        if (!SCOPES.contains(scope)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown portfolio scope");
    }

    private UUID customer(Authentication auth) {
        if (!(auth instanceof JwtAuthenticationToken token)
                || token.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer session required");
        }
        return identities.find("cognito", token.getToken().getIssuer().toString(), token.getToken().getSubject())
            .filter(account -> "ACTIVE".equals(account.status()) && "CUSTOMER".equals(account.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer not linked"));
    }
}
