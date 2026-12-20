package in.aitradingsystem.mind;

import in.aitradingsystem.provider.trendlyne.TrendlyneResearchVerdict;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs PAPER auto-trading for the Equity Swing, Equity Positional and Multibagger rooms. Exits are
 * handled before entries. Each fill is its own transaction; a failure stops only that one trade.
 * Off unless app.mind.equity-rooms.enabled=true. Virtual money only.
 */
@Component
@ConditionalOnProperty(name = "app.mind.equity-rooms.enabled", havingValue = "true")
public class MindEquityRoomScheduler {
    private static final Logger log = LoggerFactory.getLogger(MindEquityRoomScheduler.class);
    private final MindEquityRoomTrader trader;
    private final Clock clock;
    private Map<String, TrendlyneResearchVerdict.Effect> effects = Map.of();
    private Instant effectsAt = Instant.EPOCH;
    private LocalDate candidatesDay;
    private Map<String, List<MindEquityRoomTrader.Candidate>> candidates = Map.of();

    public MindEquityRoomScheduler(MindEquityRoomTrader trader, Clock clock) {
        this.trader = trader; this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.mind.equity-rooms.poll-ms:30000}", initialDelay = 60000)
    public synchronized void poll() {
        Instant now = clock.instant();
        if (!trader.automationOn()) return;
        exits(now);
        if (!trader.entryWindow(now)) return;
        entries(now);
    }

    private void exits(Instant now) {
        List<MindEquityRoomTrader.OpenTrade> open;
        try { open = trader.openTrades(); } catch (RuntimeException e) {
            log.warn("Mind equity rooms: open trades unavailable type={}", e.getClass().getSimpleName());
            return;
        }
        if (open.stream().anyMatch(t -> "MULTIBAGGER".equals(t.engine()))
                && Duration.between(effectsAt, now).compareTo(Duration.ofMinutes(30)) > 0) {
            try { effects = trader.multibaggerEffects(); effectsAt = now; } catch (RuntimeException unavailable) { /* keep last */ }
        }
        for (var t : open) {
            try {
                var r = trader.exit(t, t.stockCode() == null ? null : effects.get(t.stockCode()));
                if (r.orderId() != null) log.info("Mind PAPER room exit room={} symbol={} reason={}", t.room(), t.symbol(), r.state());
            } catch (RuntimeException e) {
                log.warn("Mind PAPER room exit failed symbol={} type={}", t.symbol(), e.getClass().getSimpleName());
            }
        }
    }

    private void entries(Instant now) {
        LocalDate day = now.atZone(MindEquityRoomTrader.IST).toLocalDate();
        List<MindEquityRoomTrader.Room> rooms;
        try { rooms = trader.rooms(); } catch (RuntimeException e) { return; }
        if (!day.equals(candidatesDay)) { candidates = new java.util.HashMap<>(); candidatesDay = day; }
        for (var room : rooms) {
            try {
                int remaining = trader.dailyEntryLimit() - trader.enteredToday(room, now);
                if (remaining <= 0) continue;
                var list = candidates.computeIfAbsent(room.engine(), engine -> "MULTIBAGGER".equals(engine)
                    ? trader.multibaggerCandidates(now) : trader.scanCandidates(room, now));
                for (var c : list) {
                    if (remaining <= 0) break;
                    try {
                        var r = trader.enter(room, c);
                        if (r.orderId() != null) {
                            remaining--;
                            log.info("Mind PAPER room entry room={} symbol={} strategy={}", room.engine(), c.symbol(), c.strategy());
                        }
                    } catch (RuntimeException e) {
                        // Often a stale or missing live quote; the candidate is retried on the next pass.
                        log.debug("Mind PAPER room entry not filled symbol={} type={}", c.symbol(), e.getClass().getSimpleName());
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Mind PAPER room pass failed room={} type={}", room.engine(), e.getClass().getSimpleName());
            }
        }
    }
}
