package in.aitradingsystem.provider.angelone;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.MindEquityDataSource.Feed;
import in.aitradingsystem.marketdata.MindEquityDataSource.FeedProgress;
import in.aitradingsystem.marketdata.MindEquityDataSource.Tick;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Samples the existing shared WebSocket cache in one bounded batch. LTP only. */
final class AngelOneMindLiveFeed implements Feed {
    private final AppAngelOneMarketFeedService source;
    private final List<Instrument> roster;
    private final Map<Long, String> keys;
    private final Runnable authorize;
    private final Clock clock;
    private final Consumer<Tick> sink;
    private final Map<Long, Instant> lastReceived = new HashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "mind-angel-one-equity");
        thread.setDaemon(true);
        return thread;
    });
    private volatile FeedProgress progress = new FeedProgress("STARTING", 0, 0, 0, 0, 0, 0);
    private long frames;
    private long rejected;
    private boolean started;

    AngelOneMindLiveFeed(AppAngelOneMarketFeedService source, List<Instrument> roster, Map<Long, String> keys,
            Runnable authorize, Clock clock, Consumer<Tick> sink) {
        this.source = source;
        this.roster = roster;
        this.keys = keys;
        this.authorize = authorize;
        this.clock = clock;
        this.sink = sink;
    }

    @Override public synchronized void start() {
        if (started || worker.isShutdown()) throw new IllegalStateException("Angel One feed cannot be started");
        started = true;
        worker.scheduleWithFixedDelay(this::sample, 0, 3, TimeUnit.SECONDS);
    }

    void sample() {
        if (worker.isShutdown()) return;
        try {
            authorize.run();
            var quotes = source.snapshot(roster);
            authorize.run();
            Instant now = clock.instant();
            int fresh = 0;
            int subscriptions = 0;
            boolean marketClosed = !quotes.isEmpty();
            for (var quote : quotes) {
                marketClosed &= "MARKET_CLOSED".equals(quote.status());
                if ("CONNECTING".equals(quote.status()) || "LIVE".equals(quote.status())
                        || "STALE".equals(quote.status()) || "RECONNECTING".equals(quote.status())) {
                    subscriptions++;
                }
                if (!"LIVE".equals(quote.status())) continue;
                if (!valid(quote, now)) continue;
                if (quote.exchangeAt().isBefore(now.minusSeconds(15))) continue;
                fresh++;
                Instant last = lastReceived.get(quote.instrumentId());
                if (last != null && !quote.receivedAt().isAfter(last)) continue;
                if (worker.isShutdown()) return;
                sink.accept(new Tick(quote.instrumentId(), keys.get(quote.instrumentId()), quote.exchangeAt(),
                        quote.exchangeAt(), quote.receivedAt(), quote.ltp(), null));
                lastReceived.put(quote.instrumentId(), quote.receivedAt());
                frames++;
            }
            String state = marketClosed ? "MARKET_CLOSED" : fresh > 0 ? "STREAMING" : "NO_FRESH_TICKS";
            progress = new FeedProgress(state, subscriptions, lastReceived.size(), fresh, frames, rejected, 0);
        } catch (RuntimeException failure) {
            progress = new FeedProgress(AppAngelOneMarketFeedService.reasonCode(failure), 0,
                    lastReceived.size(), 0, frames, rejected, 0);
        }
    }

    private boolean valid(CustomerAngelOneLiveQuoteService.LiveQuote quote, Instant now) {
        boolean valid = keys.containsKey(quote.instrumentId()) && quote.exchangeAt() != null
                && quote.receivedAt() != null && quote.ltp() != null && quote.ltp().signum() > 0
                && !quote.exchangeAt().isAfter(now) && !quote.receivedAt().isAfter(now);
        if (!valid) rejected++;
        return valid;
    }

    @Override public FeedProgress progress() { return progress; }

    @Override public synchronized void close() { worker.shutdownNow(); }
}
