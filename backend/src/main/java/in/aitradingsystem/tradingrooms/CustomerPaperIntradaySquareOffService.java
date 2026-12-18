package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketLastTickStore;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * PAPER only. Sells every open equity position in INTRADAY PAPER rooms from 15:20 IST,
 * through the normal server-quote PAPER order path. Positions owned by the Mind live
 * bridge are left to its own session exit. Never touches LIVE rooms or broker clients.
 */
@Service
public class CustomerPaperIntradaySquareOffService {
    private static final Logger log = LoggerFactory.getLogger(CustomerPaperIntradaySquareOffService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_ORDER_QTY = 10000;

    private final JdbcTemplate jdbc;
    private final CustomerPaperOrderService orders;
    private final InstrumentMasterService instruments;
    private final MarketLastTickStore ticks;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean enabled;

    public CustomerPaperIntradaySquareOffService(JdbcTemplate jdbc, CustomerPaperOrderService orders,
            InstrumentMasterService instruments, MarketLastTickStore ticks, MarketSessionCalendar calendar,
            Clock clock, @Value("${app.paper.intraday-square-off.enabled:true}") boolean enabled) {
        this.jdbc = jdbc; this.orders = orders; this.instruments = instruments;
        this.ticks = ticks; this.calendar = calendar; this.clock = clock; this.enabled = enabled;
    }

    public record Position(UUID owner, UUID room, long instrumentId, long quantity) {}
    public record Result(int sold, int skipped) {}

    /** Runs each minute 15:20-15:28 IST so a missing quote is retried. */
    @Scheduled(cron = "0 20-28 15 * * MON-FRI", zone = "Asia/Kolkata")
    public void scheduled() {
        if (enabled) squareOff(clock.instant());
    }

    public Result squareOff(Instant now) {
        if (!calendar.isInsideCashSession(now)) return new Result(0, 0);
        int sold = 0, skipped = 0;
        String day = now.atZone(IST).toLocalDate().toString();
        for (var p : openIntradayPositions()) {
            BigDecimal quote = quote(p.instrumentId(), now);
            if (quote == null) { skipped++; continue; }
            try {
                var instrument = instruments.requireActiveInstrument(p.instrumentId());
                BigDecimal limit = sellLimit(quote, instrument.tickSize());
                int qty = (int) Math.min(p.quantity(), MAX_ORDER_QTY);
                orders.submit(p.owner(), p.room(),
                        "intraday-squareoff-" + day + "-" + p.instrumentId() + "-" + qty,
                        p.instrumentId(), "SELL", qty, limit);
                sold++;
            } catch (RuntimeException e) {
                skipped++;
                log.warn("PAPER intraday square-off skipped room={} instrument={}: {}",
                        p.room(), p.instrumentId(), e.getMessage());
            }
        }
        if (sold + skipped > 0) log.info("PAPER intraday square-off sold={} skipped={}", sold, skipped);
        return new Result(sold, skipped);
    }

    List<Position> openIntradayPositions() {
        return jdbc.query("""
            SELECT p.user_id, p.room_id, p.instrument_id, SUM(p.quantity)::bigint
            FROM customer_paper_manual_position p
            JOIN customer_trading_room r ON r.id = p.room_id AND r.user_id = p.user_id
            WHERE r.mode = 'PAPER' AND r.focus = 'INTRADAY' AND r.market_scope = 'EQUITY'
              AND r.status = 'PAPER_FUNDED' AND p.quantity > 0
              AND NOT EXISTS (SELECT 1 FROM mind_live_paper_trade t
                  WHERE t.room_id = p.room_id AND t.instrument_id = p.instrument_id
                    AND t.exit_order_id IS NULL)
            GROUP BY p.user_id, p.room_id, p.instrument_id
            ORDER BY p.room_id, p.instrument_id
            """, (rs, n) -> new Position(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getLong(3), rs.getLong(4)));
    }

    private BigDecimal quote(long instrumentId, Instant now) {
        var t = ticks.lastFor(List.of(instrumentId)).get(instrumentId);
        if (t == null || t.ltp() == null || t.ltp().signum() <= 0 || t.exchangeAt() == null
                || t.exchangeAt().isAfter(now) || t.exchangeAt().isBefore(now.minusSeconds(15))) return null;
        return t.ltp();
    }

    /** Marketable SELL limit: the quote rounded down to the instrument tick. */
    static BigDecimal sellLimit(BigDecimal quote, BigDecimal tick) {
        if (tick == null || tick.signum() <= 0) throw new IllegalArgumentException("Verified tick size required");
        BigDecimal limit = quote.divide(tick, 0, RoundingMode.DOWN).multiply(tick);
        if (limit.signum() <= 0) throw new IllegalArgumentException("Quote below one tick");
        return limit.stripTrailingZeros();
    }
}
