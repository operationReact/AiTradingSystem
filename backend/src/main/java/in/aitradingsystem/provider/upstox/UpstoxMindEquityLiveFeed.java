package in.aitradingsystem.provider.upstox;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Dedicated, opt-in NSE equity V3 feed. The owner of this component must supply
 * a source-rights-verified roster and reserve the provider connection/subscription quota.
 * No customer credentials, order API, fabricated candles or persistence.
 */
public final class UpstoxMindEquityLiveFeed implements AutoCloseable {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(UpstoxMindEquityLiveFeed.class);
    private static final int MAX_KEYS = 1500;
    private static final int MAX_FRAME = 1024 * 1024;
    private static final Duration MAX_AGE = Duration.ofSeconds(15);
    public record Tick(long instrumentId, String instrumentKey, Instant tradedAt,
            Instant feedAt, Instant receivedAt, BigDecimal price, Long cumulativeVolume) {}
    public record Progress(String state, int subscriptions, int observed, int fresh,
            long frames, long rejected, long reconnects) {}
    interface Dialer { CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener); }
    private final Supplier<URI> authorize;
    private final Dialer dialer;
    private final Clock clock;
    private final Map<String, Long> roster;
    private final Consumer<Tick> sink;
    private final Map<String, Instant> lastTrade = new java.util.HashMap<>();
    private final ScheduledExecutorService control = Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "mind-upstox-feed-control"); t.setDaemon(true); return t;
    });
    private boolean wanted, closed;
    private long generation, frames, rejected, reconnects;
    private int retry;
    private String state = "STOPPED";
    private WebSocket socket;
    private final UpstoxSharedSocket shared;

    public UpstoxMindEquityLiveFeed(UpstoxAnalyticsSource source, Clock clock,
            Map<String, Long> verifiedRoster, Consumer<Tick> sink) {
        this(source::authorizeFnoMarketFeedV3, productionDialer(), clock, verifiedRoster, sink,
                UpstoxSharedSocket.INSTANCE);
        if (!source.enabled()) { close(); throw new IllegalStateException("UPSTOX_ANALYTICS_DISABLED"); }
    }

    private static Dialer productionDialer() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        return (uri, listener) -> http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(15))
                .buildAsync(uri, listener);
    }

    UpstoxMindEquityLiveFeed(Supplier<URI> authorize, Dialer dialer, Clock clock,
            Map<String, Long> verifiedRoster, Consumer<Tick> sink) {
        this(authorize, dialer, clock, verifiedRoster, sink, new UpstoxSharedSocket());
    }

    UpstoxMindEquityLiveFeed(Supplier<URI> authorize, Dialer dialer, Clock clock,
            Map<String, Long> verifiedRoster, Consumer<Tick> sink, UpstoxSharedSocket shared) {
        if (authorize == null || dialer == null || clock == null || sink == null
                || verifiedRoster == null || verifiedRoster.isEmpty() || verifiedRoster.size() > MAX_KEYS
                || verifiedRoster.entrySet().stream().anyMatch(e -> !UpstoxFnoV3FeedCodec.validSpotKey(e.getKey())
                    || e.getValue() == null || e.getValue() < 1)
                || Set.copyOf(verifiedRoster.values()).size() != verifiedRoster.size())
            throw new IllegalArgumentException("invalid equity feed roster");
        this.authorize = authorize; this.dialer = dialer; this.clock = clock;
        this.roster = Map.copyOf(verifiedRoster); this.sink = sink; this.shared = shared;
    }

    public synchronized void start() {
        if (closed) throw new IllegalStateException("feed closed");
        if (wanted) return;
        wanted = true;
        shared.expect(this);
        state = "CONNECTING";
        long attempt = ++generation;
        control.execute(() -> connect(attempt));
    }

    private void connect(long attempt) {
        synchronized (this) { if (!wanted || generation != attempt) return; state = "CONNECTING"; }
        try {
            URI uri = authorize.get(); // existing source validates TLS host/path and issues a fresh one-use URL
            synchronized (this) { if (!wanted || generation != attempt) return; }
            dialer.connect(uri, new Listener(attempt)).whenComplete((ws, failure) -> {
                if (failure != null) {
                    LOG.warn("Upstox equity socket refused: {}", UpstoxFeedFailure.describe(failure));
                    reconnect(attempt);
                }
                else synchronized (this) { if (!wanted || generation != attempt) ws.abort(); }
            });
        } catch (RuntimeException ex) { reconnect(attempt); }
    }

    private synchronized void reconnect(long attempt) {
        if (!wanted || generation != attempt) return;
        long next = ++generation;
        if (socket != null) { socket.abort(); socket = null; }
        shared.lost(this);
        lastTrade.clear(); // old socket observations cannot count as current coverage
        reconnects++;
        state = "RECONNECTING";
        long delay = Math.min(60, 1L << Math.min(retry++, 6));
        control.schedule(() -> connect(next), delay, TimeUnit.SECONDS);
    }

    static List<byte[]> commands(Set<String> keys) {
        if (keys == null || keys.isEmpty() || keys.size() > MAX_KEYS
                || keys.stream().anyMatch(k -> !UpstoxFnoV3FeedCodec.validSpotKey(k)))
            throw new IllegalArgumentException("invalid equity subscriptions");
        var ordered = keys.stream().sorted().toList();
        var result = new java.util.ArrayList<byte[]>();
        for (int i = 0; i < ordered.size(); i += 64) {
            var part = ordered.subList(i, Math.min(i + 64, ordered.size()));
            result.add(UpstoxFnoV3FeedCodec.subscription("sub", "full", part, Set.copyOf(part)));
        }
        return List.copyOf(result);
    }

    private synchronized void consume(long attempt, WebSocket ws, byte[] bytes) {
        if (!wanted || generation != attempt || socket != ws) return;
        var frame = UpstoxFnoV3FeedCodec.decode(bytes, roster.keySet());
        Instant now = clock.instant();
        frames++;
        for (var tick : frame.ticks()) {
            Long id = roster.get(tick.instrumentKey());
            if (id == null && UpstoxFnoV3FeedCodec.validKey(tick.instrumentKey())) continue; // shared F&O tick
            if (id == null || !fresh(tick.feedAt(), now) || !fresh(tick.tradedAt(), now)
                    || tick.tradedAt().isAfter(tick.feedAt()) || tick.ltp() == null || tick.ltp().signum() <= 0
                    || (lastTrade.containsKey(tick.instrumentKey())
                        && tick.tradedAt().isBefore(lastTrade.get(tick.instrumentKey())))) {
                rejected++; continue;
            }
            sink.accept(new Tick(id, tick.instrumentKey(), tick.tradedAt(), tick.feedAt(),
                    now, tick.ltp(), tick.volume()));
            lastTrade.put(tick.instrumentKey(), tick.tradedAt());
        }
        if (!lastTrade.isEmpty()) { state = "STREAMING"; retry = 0; }
    }

    private static boolean fresh(Instant value, Instant now) {
        return value != null && !value.isAfter(now) && !value.isBefore(now.minus(MAX_AGE));
    }

    public synchronized Progress progress() {
        Instant now = clock.instant();
        int fresh = (int) lastTrade.values().stream().filter(t -> fresh(t, now)).count();
        return new Progress(state, wanted ? roster.size() : 0, lastTrade.size(), fresh,
                frames, rejected, reconnects);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true; wanted = false; generation++; state = "STOPPED";
        if (socket != null) { socket.abort(); socket = null; }
        shared.ended(this);
        lastTrade.clear(); control.shutdownNow();
    }

    private final class Listener implements WebSocket.Listener {
        private final long attempt;
        private final ByteArrayOutputStream fragments = new ByteArrayOutputStream();
        Listener(long attempt) { this.attempt = attempt; }
        @Override public void onOpen(WebSocket ws) {
            synchronized (UpstoxMindEquityLiveFeed.this) {
                if (!wanted || generation != attempt) { ws.abort(); return; }
                socket = ws; state = "SUBSCRIBING";
            }
            CompletableFuture<WebSocket> chain = CompletableFuture.completedFuture(ws);
            for (byte[] command : commands(roster.keySet())) {
                chain = chain.thenCompose(previous -> {
                    synchronized (UpstoxMindEquityLiveFeed.this) {
                        if (!wanted || generation != attempt || socket != ws)
                            return CompletableFuture.failedFuture(new IllegalStateException("stale socket"));
                    }
                    return ws.sendBinary(ByteBuffer.wrap(command), true);
                });
            }
            chain.whenComplete((ignored, err) -> {
                if (err != null) reconnect(attempt);
                else synchronized (UpstoxMindEquityLiveFeed.this) {
                    if (wanted && generation == attempt && "SUBSCRIBING".equals(state))
                        state = "AWAITING_TICKS";
                    // Only after the equity subscriptions are sent: sends must not overlap.
                    if (wanted && generation == attempt && socket == ws) shared.open(UpstoxMindEquityLiveFeed.this, ws);
                }
            });
            ws.request(1);
        }
        @Override public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            try {
                if (data.remaining() > MAX_FRAME - fragments.size()) throw new IllegalArgumentException("oversize");
                byte[] part = new byte[data.remaining()]; data.get(part); fragments.writeBytes(part);
                if (last) {
                    byte[] frame = fragments.toByteArray(); fragments.reset(); consume(attempt, ws, frame);
                    boolean current;
                    synchronized (UpstoxMindEquityLiveFeed.this) {
                        current = wanted && generation == attempt && socket == ws;
                    }
                    if (current) shared.frame(UpstoxMindEquityLiveFeed.this, frame);
                }
                ws.request(1);
            } catch (RuntimeException ex) {
                fragments.reset();
                synchronized (UpstoxMindEquityLiveFeed.this) { if (generation == attempt) rejected++; }
                reconnect(attempt);
            }
            return CompletableFuture.completedFuture(null);
        }
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence text, boolean last) {
            synchronized (UpstoxMindEquityLiveFeed.this) { if (generation == attempt) rejected++; }
            ws.request(1); return CompletableFuture.completedFuture(null);
        }
        @Override public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            reconnect(attempt); return CompletableFuture.completedFuture(null);
        }
        @Override public void onError(WebSocket ws, Throwable error) { reconnect(attempt); }
    }
}
