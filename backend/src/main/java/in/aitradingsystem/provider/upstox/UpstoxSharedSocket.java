package in.aitradingsystem.provider.upstox;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;

/**
 * Lets the F&O feed ride on the equity feed's Upstox socket. Upstox limits concurrent sockets per
 * user and answers HTTP 403 beyond the limit, which left options without prices while equity ran.
 *
 * The F&O feed keeps its own subscriptions, freshness checks and lifecycle: it sees a normal
 * WebSocket whose sends go to the shared socket. Closing that view never closes the equity socket.
 * No lock is held while calling either feed.
 */
final class UpstoxSharedSocket {
    static final UpstoxSharedSocket INSTANCE = new UpstoxSharedSocket();
    /** Only frames naming a derivative instrument are passed on, so equity frames are not decoded twice. */
    private static final byte[] DERIVATIVE = {'_', 'F', 'O', '|'};

    private Object host;
    private WebSocket real;
    private Guest guest;

    /** The equity feed wants a socket; the F&O feed must wait for it rather than take the only slot. */
    synchronized void expect(Object owner) { host = owner; }

    synchronized void open(Object owner, WebSocket socket) {
        if (host == owner) real = socket;
    }

    /** The equity socket dropped; it will reconnect by itself. */
    void lost(Object owner) { drop(owner, false); }

    /** The equity feed ended; the F&O feed may open its own socket again. */
    void ended(Object owner) { drop(owner, true); }

    private void drop(Object owner, boolean ended) {
        Guest dropped;
        synchronized (this) {
            if (host != owner) return;
            if (ended) host = null;
            real = null;
            dropped = guest;
            guest = null;
        }
        if (dropped != null) dropped.listener.onClose(dropped, 1001, "shared socket ended");
    }

    void frame(Object owner, byte[] frame) {
        Guest target;
        synchronized (this) {
            if (host != owner) return;
            target = guest;
        }
        if (target != null && namesDerivative(frame))
            target.listener.onBinary(target, ByteBuffer.wrap(frame), true);
    }

    /** Null when no equity feed is active, so the caller should open its own socket. */
    CompletableFuture<WebSocket> attach(WebSocket.Listener listener) {
        Guest joined;
        synchronized (this) {
            if (host == null) return null;
            if (real == null)
                return CompletableFuture.failedFuture(new IllegalStateException("SHARED_SOCKET_NOT_READY"));
            joined = new Guest(real, listener);
            guest = joined;
        }
        listener.onOpen(joined);
        return CompletableFuture.completedFuture(joined);
    }

    private synchronized void detach(Guest leaving) { if (guest == leaving) guest = null; }

    static boolean namesDerivative(byte[] frame) {
        outer:
        for (int i = 0; i <= frame.length - DERIVATIVE.length; i++) {
            for (int j = 0; j < DERIVATIVE.length; j++) if (frame[i + j] != DERIVATIVE[j]) continue outer;
            return true;
        }
        return false;
    }

    private final class Guest implements WebSocket {
        private final WebSocket shared;
        private final Listener listener;
        private volatile boolean left;

        private Guest(WebSocket shared, Listener listener) { this.shared = shared; this.listener = listener; }

        @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            if (left) return CompletableFuture.failedFuture(new IllegalStateException("SHARED_SOCKET_LEFT"));
            return shared.sendBinary(data, last).thenApply(ignored -> this);
        }
        @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) { return unsupported(); }
        @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer message) { return unsupported(); }
        @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer message) { return unsupported(); }
        @Override public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            abort();
            return CompletableFuture.completedFuture(this);
        }
        @Override public void request(long n) { /* The equity feed controls demand. */ }
        @Override public String getSubprotocol() { return shared.getSubprotocol(); }
        @Override public boolean isOutputClosed() { return left || shared.isOutputClosed(); }
        @Override public boolean isInputClosed() { return left || shared.isInputClosed(); }
        @Override public void abort() { left = true; detach(this); }

        private CompletableFuture<WebSocket> unsupported() {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
    }
}
