package in.aitradingsystem.provider.upstox;

import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UpstoxMindEquityLiveFeedTest {
    private static final String KEY = "NSE_EQ|INE002A01018";
    private static final Instant NOW = Instant.parse("2026-11-13T09:15:02Z");

    @Test void subscriptionCommandsCover1500DistinctEquitiesExactlyOnce() {
        Set<String> roster = IntStream.range(0, 1500)
                .mapToObj(i -> String.format(java.util.Locale.ROOT,"NSE_EQ|IN%010d",i))
                .collect(Collectors.toSet());
        var commands = UpstoxMindEquityLiveFeed.commands(roster);
        assertEquals(24, commands.size());
        var seen = new HashSet<String>();
        for (byte[] bytes : commands) {
            String json = new String(bytes, StandardCharsets.UTF_8);
            assertTrue(json.contains("\"mode\":\"full\""));
            var matcher = Pattern.compile("NSE_EQ\\|IN[A-Z0-9]{10}").matcher(json);
            int count = 0;
            while (matcher.find()) { assertTrue(seen.add(matcher.group())); count++; }
            assertTrue(count >= 1 && count <= 64);
        }
        assertEquals(roster, seen);
        assertThrows(IllegalArgumentException.class, () ->
                UpstoxMindEquityLiveFeed.commands(Set.of("NSE_FO|123")));
    }

    @Test void subscribedFreshBinaryFramesReachSinkButForeignKeysDoNot() throws Exception {
        var listener = new CompletableFuture<WebSocket.Listener>();
        var ws = mock(WebSocket.class);
        when(ws.sendBinary(any(ByteBuffer.class), eq(true))).thenReturn(CompletableFuture.completedFuture(ws));
        var ticks = new java.util.ArrayList<UpstoxMindEquityLiveFeed.Tick>();
        try (var feed = new UpstoxMindEquityLiveFeed(() -> URI.create("wss://fixture.invalid"),
                (uri, callback) -> {
                    callback.onOpen(ws);
                    listener.complete(callback);
                    return CompletableFuture.completedFuture(ws);
                }, Clock.fixed(NOW, ZoneOffset.UTC), Map.of(KEY, 7L), ticks::add)) {
            feed.start();
            var l = listener.get(5, TimeUnit.SECONDS);
            assertEquals(0, feed.progress().fresh());
            byte[] frame = UpstoxFnoV3FeedCodecTest.firstLevelFor(KEY);
            int mid = frame.length / 2;
            l.onBinary(ws, ByteBuffer.wrap(frame, 0, mid), false);
            assertTrue(ticks.isEmpty());
            l.onBinary(ws, ByteBuffer.wrap(frame, mid, frame.length-mid), true);
            assertEquals(1, ticks.size());
            assertEquals(7L, ticks.getFirst().instrumentId());
            assertEquals(1, feed.progress().fresh());
            l.onBinary(ws, ByteBuffer.wrap(UpstoxFnoV3FeedCodecTest.firstLevelFor("NSE_EQ|INE000A00001")), true);
            assertEquals(1, ticks.size());
            feed.close();
            l.onBinary(ws, ByteBuffer.wrap(frame), true);
            assertEquals(1, ticks.size());
            assertEquals(0, feed.progress().fresh());
        }
    }

    @Test void staleFrameCannotInflateCoverage() throws Exception {
        var listener = new CompletableFuture<WebSocket.Listener>();
        var ws = mock(WebSocket.class);
        when(ws.sendBinary(any(ByteBuffer.class), eq(true))).thenReturn(CompletableFuture.completedFuture(ws));
        try (var feed = new UpstoxMindEquityLiveFeed(() -> URI.create("wss://fixture.invalid"),
                (uri, callback) -> { callback.onOpen(ws); listener.complete(callback);
                    return CompletableFuture.completedFuture(ws); },
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC), Map.of(KEY, 7L), tick -> fail("stale tick"))) {
            feed.start();
            listener.get(5, TimeUnit.SECONDS).onBinary(ws,
                    ByteBuffer.wrap(UpstoxFnoV3FeedCodecTest.firstLevelFor(KEY)), true);
            assertEquals(0, feed.progress().fresh());
            assertEquals(1, feed.progress().rejected());
        }
    }
}
