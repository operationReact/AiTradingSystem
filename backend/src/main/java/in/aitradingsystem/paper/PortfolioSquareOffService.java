package in.aitradingsystem.paper;

import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.domain.ProductType;
import in.aitradingsystem.domain.Side;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Manual square-off of open INTRADAY PAPER positions, for one symbol or the whole portfolio.
 *
 * <p>Each square-off is a SELL that goes through the normal PAPER risk and accounting path, so the holdings
 * bound applies. The kill switch does not block it. The idempotency key derives from the caller's request id
 * and the position identity, so a retried request replays the original orders and cannot sell twice.
 */
@Service
public class PortfolioSquareOffService {
    private final JdbcClient jdbc;
    private final PaperTradingService trading;
    private final AuditService audit;
    private final Clock clock;

    public PortfolioSquareOffService(JdbcClient jdbc, PaperTradingService trading, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.trading = trading;
        this.audit = audit;
        this.clock = clock;
    }

    public record Result(String scope, int positionsFound, int submitted, int replayed, int rejected,
                         List<String> orderIds) {}

    record OpenPosition(Long instrumentId, String symbol, int quantity, BigDecimal referencePrice) {}

    public Result squareOffPortfolio(String requestId, String actor) {
        return submit("PORTFOLIO", null, requestId, actor);
    }

    public Result squareOffPosition(String symbol, String requestId, String actor) {
        if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("symbol is required");
        return submit("POSITION", symbol.trim(), requestId, actor);
    }

    private Result submit(String scope, String symbol, String requestId, String actor) {
        String request = requireId(requestId);
        String who = requireText(actor);
        Instant now = clock.instant();
        List<OpenPosition> positions = openIntradayPositions(now, symbol);

        int submitted = 0;
        int replayed = 0;
        int rejected = 0;
        List<String> orderIds = new ArrayList<>();
        for (OpenPosition position : positions) {
            String identity = position.instrumentId() == null ? position.symbol()
                : Long.toString(position.instrumentId());
            OrderCommand command = new OrderCommand(position.symbol(), Side.SELL, position.quantity(),
                position.referencePrice(), null, null, now, ProductType.INTRADAY, null, "MANUAL",
                "MANUAL_SQUARE_OFF");
            var result = trading.placeOrder(command, "manual-squareoff:" + request + ":" + identity);
            orderIds.add(result.order().id().toString());
            if (result.replayed()) {
                replayed++;
                continue;
            }
            if ("REJECTED".equals(result.order().status())) {
                rejected++;
            } else {
                submitted++;
            }
            audit.record("MANUAL_SQUARE_OFF", "PAPER_ORDER", result.order().id().toString(), Map.of(
                "actor", who, "scope", scope, "requestId", request, "symbol", position.symbol(),
                "quantity", position.quantity(), "status", result.order().status()));
        }
        audit.record("MANUAL_SQUARE_OFF_REQUESTED", "PAPER_POSITION", scope,
            Map.of("actor", who, "requestId", request, "positionsFound", positions.size(),
                "submitted", submitted, "replayed", replayed, "rejected", rejected));
        return new Result(scope, positions.size(), submitted, replayed, rejected, List.copyOf(orderIds));
    }

    private List<OpenPosition> openIntradayPositions(Instant now, String symbol) {
        String filter = symbol == null ? "" : " AND p.symbol = :symbol";
        var query = jdbc.sql("""
                SELECT p.instrument_id, p.symbol, p.quantity,
                       COALESCE(
                           (SELECT mc.close_price FROM market_candle mc
                             WHERE p.instrument_id IS NOT NULL AND mc.instrument_id = p.instrument_id
                               AND mc.candle_time <= :now
                             ORDER BY mc.candle_time DESC, mc.candle_id DESC LIMIT 1),
                           p.average_price,
                           p.cost_basis / p.quantity
                       ) reference_price
                  FROM paper_position p
                 WHERE p.product_type = 'INTRADAY' AND p.quantity > 0
                """ + filter + """
                 ORDER BY p.symbol, p.instrument_id NULLS LAST
                """)
            .param("now", java.time.OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC));
        if (symbol != null) query = query.param("symbol", symbol);
        return query.query((rs, row) -> new OpenPosition(rs.getObject("instrument_id", Long.class),
            rs.getString("symbol"), rs.getInt("quantity"), rs.getBigDecimal("reference_price"))).list();
    }

    private static String requireId(String requestId) {
        if (requestId == null || !requestId.trim().matches("[A-Za-z0-9._:-]{8,100}")) {
            throw new IllegalArgumentException("requestId is required (8-100 letters, digits, . _ : -)");
        }
        return requestId.trim();
    }

    private static String requireText(String value) {
        if (value == null || value.isBlank() || value.trim().length() > 200) {
            throw new IllegalArgumentException("actor is required (1-200 characters)");
        }
        return value.trim();
    }
}
