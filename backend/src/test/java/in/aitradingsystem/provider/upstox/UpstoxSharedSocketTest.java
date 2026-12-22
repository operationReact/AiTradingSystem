package in.aitradingsystem.provider.upstox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class UpstoxSharedSocketTest {
    private static final String EQUITY = "NSE_EQ|INE002A01018";
    private static final String OPTION = "NSE_FO|61001";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-13T09:15:02Z"), ZoneOffset.UTC);

    private final UpstoxSharedSocket shared = new UpstoxSharedSocket();
    private final UpstoxAnalyticsSource source = mock(UpstoxAnalyticsSource.class);
    private final WebSocket ws = mock(WebSocket.class);

    private UpstoxFnoV3LiveFeedService options() {
        when(source.enabled()).thenReturn(true);
        when(source.authorizeFnoMarketFeedV3()).thenReturn(URI.create("wss://fixture.invalid"));
        when(ws.sendBinary(any(ByteBuffer.class), eq(true))).thenReturn(CompletableFuture.completedFuture(ws));
        var service = new UpstoxFnoV3LiveFeedService(source, CLOCK,
            (uri, listener) -> new CompletableFuture<>(), mock(ScheduledExecutorService.class));
        service.shareSocket(shared);
        return service;
    }

    @Test
    void optionPricesArriveOverTheEquitySocketWithoutASecondConnection() throws Exception {
        var options = options();
        var listener = new CompletableFuture<WebSocket.Listener>();
        var equityTicks = new java.util.ArrayList<UpstoxMindEquityLiveFeed.Tick>();
        try (var equity = new UpstoxMindEquityLiveFeed(() -> URI.create("wss://fixture.invalid"),
                (uri, callback) -> {
                    callback.onOpen(ws);
                    listener.complete(callback);
                    return CompletableFuture.completedFuture(ws);
                }, CLOCK, Map.of(EQUITY, 7L), equityTicks::add, shared)) {
            equity.start();
            var equityListener = listener.get(5, TimeUnit.SECONDS);
            options.start(List.of(OPTION));
            verify(source, never()).authorizeFnoMarketFeedV3();
            verify(ws, times(2)).sendBinary(any(ByteBuffer.class), eq(true));

            equityListener.onBinary(ws, ByteBuffer.wrap(UpstoxFnoV3FeedCodecTest.firstLevelFor(EQUITY)), true);
            assertThat(equityTicks).hasSize(1);
            assertThat(options.status().decodedFrames()).isZero();

            equityListener.onBinary(ws, ByteBuffer.wrap(UpstoxFnoV3FeedCodecTest.firstLevelFor(OPTION)), true);
            assertThat(options.eligiblePaperQuote(OPTION)).isPresent();
            assertThat(equityTicks).hasSize(1);
            assertThat(equity.progress().rejected()).isZero();

            options.stop();
            verify(ws, never()).abort();
            assertThat(options.eligiblePaperQuote(OPTION)).isEmpty();

            options.start(List.of(OPTION));
            equityListener.onBinary(ws, ByteBuffer.wrap(UpstoxFnoV3FeedCodecTest.firstLevelFor(OPTION)), true);
            assertThat(options.eligiblePaperQuote(OPTION)).isPresent();
            equityListener.onClose(ws, 1006, "lost");
            assertThat(options.eligiblePaperQuote(OPTION)).isEmpty();
            assertThat(options.status().state()).isEqualTo("RECONNECTING");
        } finally {
            options.shutdown();
        }
    }

    @Test
    void waitsForAnExpectedEquitySocketAndDialsAloneWhenThereIsNone() {
        var host = new Object();
        var waiting = options();
        shared.expect(host);
        waiting.start(List.of(OPTION));
        verify(source, never()).authorizeFnoMarketFeedV3();
        assertThat(waiting.status().state()).isEqualTo("RECONNECTING");
        waiting.shutdown();

        shared.ended(host);
        var alone = options();
        alone.start(List.of(OPTION));
        verify(source, times(1)).authorizeFnoMarketFeedV3();
        alone.shutdown();
    }
}
