package in.aitradingsystem.provider.upstox;

import java.net.http.WebSocketHandshakeException;

/** Safe reason for a refused or dropped feed socket. Never includes messages, URLs or bodies. */
final class UpstoxFeedFailure {
    private UpstoxFeedFailure() {}

    static String describe(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof WebSocketHandshakeException refused) {
                var response = refused.getResponse();
                return response == null ? "HANDSHAKE_REFUSED" : "HANDSHAKE_HTTP_" + response.statusCode();
            }
        }
        Throwable root = failure;
        for (int depth = 0; root != null && root.getCause() != null && depth < 8; depth++) root = root.getCause();
        return root == null ? "NO_SOCKET" : root.getClass().getSimpleName();
    }
}
