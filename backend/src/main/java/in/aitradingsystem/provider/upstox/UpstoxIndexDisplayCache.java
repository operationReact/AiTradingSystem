package in.aitradingsystem.provider.upstox;

import in.aitradingsystem.marketdata.MarketOverviewService;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Display-only index values for the market overview from the owner's Upstox data session:
 * live snapshot values inside the cash session, completed-session daily closes outside it.
 * Never used to price, authorize or place an order.
 */
@Component
public class UpstoxIndexDisplayCache implements MarketOverviewService.IndexDisplaySource {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(UpstoxIndexDisplayCache.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final String DAILY_SOURCE = "UPSTOX_INDEX_DAILY_CLOSE";
    public static final String LIVE_SOURCE = "UPSTOX_INDEX_SNAPSHOT";
    /** index_code in market_index_definition → Upstox instrument key and display name. */
    static final Map<String, String[]> KEYS = Map.of(
        "NIFTY50", new String[]{"NSE_INDEX|Nifty 50", "Nifty 50"},
        "BANKNIFTY", new String[]{"NSE_INDEX|Nifty Bank", "Nifty Bank"},
        "NIFTYNXT50", new String[]{"NSE_INDEX|Nifty Next 50", "Nifty Next 50"},
        "NIFTYIT", new String[]{"NSE_INDEX|Nifty IT", "Nifty IT"},
        "NIFTYAUTO", new String[]{"NSE_INDEX|Nifty Auto", "Nifty Auto"},
        "INDIAVIX", new String[]{"NSE_INDEX|India VIX", "India VIX"},
        "SENSEX", new String[]{"BSE_INDEX|SENSEX", "Sensex"});

    private final UpstoxAnalyticsSource upstox;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private volatile Map<String, MarketOverviewService.IndexRow> closes = Map.of();
    private volatile Map<String, MarketOverviewService.IndexRow> live = Map.of();

    public UpstoxIndexDisplayCache(UpstoxAnalyticsSource upstox, MarketSessionCalendar calendar, Clock clock) {
        this.upstox = upstox; this.calendar = calendar; this.clock = clock;
    }

    /** Rows usable now: live values within two minutes inside the session, else the latest completed close. */
    @Override
    public List<MarketOverviewService.IndexRow> current() {
        Instant now = clock.instant();
        var out = new LinkedHashMap<String, MarketOverviewService.IndexRow>(closes);
        if (calendar.isInsideCashSession(now))
            live.forEach((code, row) -> {
                if (!row.exchangeAt().isBefore(now.minusSeconds(120))) out.put(code, row);
            });
        return List.copyOf(out.values());
    }

    List<MarketSession> completed(Instant now) {
        var result = new ArrayList<MarketSession>();
        var today = now.atZone(IST).toLocalDate();
        for (int i = 0; i < 20 && result.size() < 2; i++) {
            var session = calendar.session(today.minusDays(i));
            if (session != null && session.tradingDay() && !now.isBefore(session.close().toInstant())) result.add(session);
        }
        return result;
    }

    @Scheduled(initialDelayString = "45000", fixedDelayString = "60000")
    public void refresh() {
        if (!upstox.enabled()) return;
        Instant now = clock.instant();
        try {
            if (calendar.isInsideCashSession(now)) refreshLive(now);
            refreshCloses(now);
        } catch (RuntimeException e) {
            LOG.debug("Upstox index display refresh unavailable ({})", e.getClass().getSimpleName());
        }
    }

    private void refreshLive(Instant now) {
        var keys = KEYS.values().stream().map(v -> v[0]).toList();
        var snaps = upstox.indexSnapshots(keys, now);
        var updated = new HashMap<String, MarketOverviewService.IndexRow>();
        KEYS.forEach((code, v) -> {
            var s = snaps.get(v[0]);
            var close = closes.get(code);
            if (s == null || close == null) return;   // change % needs a verified previous close
            BigDecimal prev = close.ltp();
            updated.put(code, new MarketOverviewService.IndexRow(code, v[1], s.value(), prev, pct(s.value(), prev),
                s.value(), s.value(), s.value(), 0L, s.providerSnapshotAt(), "LIVE", LIVE_SOURCE));
        });
        live = Map.copyOf(updated);
    }

    private void refreshCloses(Instant now) {
        var sessions = completed(now);
        if (sessions.size() != 2) return;
        var recent = sessions.getFirst(); var previous = sessions.getLast();
        Instant closeAt = recent.close().toInstant();
        var updated = new HashMap<String, MarketOverviewService.IndexRow>();
        int fetched = 0;
        for (var e : KEYS.entrySet()) {
            var cached = closes.get(e.getKey());
            if (cached != null && cached.exchangeAt().equals(closeAt)) { updated.put(e.getKey(), cached); continue; }
            try {
                var bars = upstox.historicalOptionUnderlyingDailyCandles(e.getValue()[0], previous.tradeDate().minusDays(1),
                    recent.tradeDate());
                fetched++;
                build(e.getKey(), e.getValue()[1], bars, recent, previous).ifPresent(r -> updated.put(e.getKey(), r));
            } catch (RuntimeException unavailable) {
                LOG.debug("Upstox index close unavailable for {} ({})", e.getKey(), unavailable.getClass().getSimpleName());
            }
        }
        if (!updated.isEmpty()) closes = Map.copyOf(updated);
        if (fetched > 0) LOG.info("Upstox index daily-close refresh: {} rows for {}", updated.size(), recent.tradeDate());
    }

    static Optional<MarketOverviewService.IndexRow> build(String code, String name, List<UpstoxAnalyticsSource.Candle> bars,
            MarketSession recent, MarketSession previous) {
        UpstoxAnalyticsSource.Candle a = null, b = null;
        for (var bar : bars) {
            LocalDate d = bar.time().atZone(IST).toLocalDate();
            if (d.equals(recent.tradeDate())) a = bar;
            else if (d.equals(previous.tradeDate())) b = bar;
        }
        if (a == null || b == null || a.close().signum() <= 0 || b.close().signum() <= 0) return Optional.empty();
        return Optional.of(new MarketOverviewService.IndexRow(code, name, a.close(), b.close(), pct(a.close(), b.close()),
            a.open(), a.high(), a.low(), a.volume(), recent.close().toInstant(), "LAST_CLOSE", DAILY_SOURCE));
    }

    static BigDecimal pct(BigDecimal now, BigDecimal prev) {
        return now.subtract(prev).multiply(BigDecimal.valueOf(100)).divide(prev, 2, RoundingMode.HALF_UP);
    }
}
