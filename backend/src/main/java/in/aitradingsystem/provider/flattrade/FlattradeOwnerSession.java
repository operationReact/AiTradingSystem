package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.security.SecureRandom;
import java.time.*;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Single-owner, single-instance Pi session lifecycle. The browser launch ticket
 * and callback cookie are independent, single-use, short-lived capabilities.
 * No session is persisted or restored after restart. Never expose these records
 * to a public controller without the owner gate and secure cookie binding.
 */
@Service
public final class FlattradeOwnerSession {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime RESET_START = LocalTime.of(5, 0);
    private static final LocalTime RESET_END = LocalTime.of(6, 0);
    private static final Duration LOGIN_TTL = Duration.ofMinutes(5);
    private final FlattradePiClient pi;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final boolean enabled;
    private final String key;
    private final String secret;
    private final String client;
    private Pending pending;
    private Connected connected;

    @Autowired
    public FlattradeOwnerSession(ObjectMapper mapper,
            @Value("${MINTTICK_FLATTRADE_ENABLED:false}") boolean enabled,
            @Value("${MINTTICK_FLATTRADE_API_KEY:}") String key,
            @Value("${MINTTICK_FLATTRADE_API_SECRET:}") String secret,
            @Value("${MINTTICK_FLATTRADE_CLIENT_ID:}") String client,
            @Value("${MINTTICK_FLATTRADE_SSM_ENABLED:false}") boolean useSsm) {
        this(new FlattradePiClient(mapper), Clock.systemUTC(), enabled,
             FlattradeSsmCredentials.resolve(enabled, useSsm, key, secret), client);
    }

    private FlattradeOwnerSession(FlattradePiClient pi, Clock clock, boolean enabled,
            FlattradeSsmCredentials.Credentials credentials, String client) {
        this(pi, clock, enabled, credentials.key(), credentials.secret(), client);
    }

    FlattradeOwnerSession(FlattradePiClient pi, Clock clock, boolean enabled,
                          String key, String secret, String client) {
        this.pi = Objects.requireNonNull(pi);
        this.clock = Objects.requireNonNull(clock);
        this.enabled = enabled;
        this.key = Objects.requireNonNull(key);
        this.secret = Objects.requireNonNull(secret);
        this.client = Objects.requireNonNull(client);
    }

    public record Status(boolean configured, boolean connected, Instant expiresAt,
                         boolean liveExecutionEnabled) {}
    public record Launch(String ticket) {
        @Override public String toString() { return "FlattradeLaunch[redacted]"; }
    }
    public record BrowserLaunch(URI authorizationUrl, String cookie) {
        @Override public String toString() { return "FlattradeBrowserLaunch[redacted]"; }
    }
    private record Pending(UUID owner, String ticketHash, String cookieHash, Instant expiry) {}
    private record Connected(UUID owner, FlattradePiClient.Session session, Instant expiry) {}

    private boolean configured() {
        return enabled && !key.isBlank() && key.length() <= 1024
            && !secret.isBlank() && secret.length() <= 4096
            && client.matches("[A-Za-z0-9_-]{1,128}");
    }

    static Instant nextReset(Instant now) {
        ZonedDateTime local = now.atZone(IST);
        ZonedDateTime reset = local.toLocalDate().atTime(RESET_START).atZone(IST);
        return (reset.isAfter(local) ? reset : reset.plusDays(1)).toInstant();
    }

    private void requireReady() {
        if (!configured()) throw failure("FLATTRADE_NOT_CONFIGURED");
        LocalTime now = clock.instant().atZone(IST).toLocalTime();
        if (!now.isBefore(RESET_START) && now.isBefore(RESET_END))
            throw failure("FLATTRADE_DAILY_RESET_WINDOW");
    }

    private void expire() {
        Instant now = clock.instant();
        if (pending != null && !now.isBefore(pending.expiry())) pending = null;
        if (connected != null && !now.isBefore(connected.expiry())) connected = null;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean matches(String presented, String hash) {
        if (presented == null || !presented.matches("[A-Za-z0-9_-]{43}") || hash == null)
            return false;
        return java.security.MessageDigest.isEqual(
            FlattradePiClient.digest(presented).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
            hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static FlattradePiClient.ProviderFailure failure(String code) {
        return new FlattradePiClient.ProviderFailure(code);
    }

    /** Caller must first authenticate and authorize the exact configured owner. */
    public synchronized Launch start(UUID owner) {
        Objects.requireNonNull(owner);
        requireReady();
        expire();
        String ticket = randomToken();
        pending = new Pending(owner, FlattradePiClient.digest(ticket), null,
                              clock.instant().plus(LOGIN_TTL));
        return new Launch(ticket);
    }

    /** First-party browser navigation consumes the launch ticket and sets a new cookie. */
    public synchronized BrowserLaunch openBrowser(String ticket) {
        requireReady();
        expire();
        if (pending == null || !matches(ticket, pending.ticketHash()))
            throw failure("FLATTRADE_LOGIN_STATE_INVALID");
        String cookie = randomToken();
        pending = new Pending(pending.owner(), null, FlattradePiClient.digest(cookie),
                              pending.expiry());
        return new BrowserLaunch(pi.authorizationUrl(key), cookie);
    }

    /** Pi V2 documents request_code only; the exchanged token response must
     * independently match the configured broker account. */
    public synchronized void complete(String cookie, String code) {
        complete(cookie, code, client);
    }

    /** Callback must carry the same browser's HttpOnly, Secure, SameSite=Lax cookie. */
    public synchronized void complete(String cookie, String code, String returnedClient) {
        requireReady();
        expire();
        if (pending == null || !matches(cookie, pending.cookieHash()))
            throw failure("FLATTRADE_LOGIN_STATE_INVALID");
        UUID owner = pending.owner();
        pending = null; // consume before exchange, including declined or malformed callbacks
        if (!client.equals(returnedClient) || code == null || code.isBlank() || code.length() > 2048)
            throw failure("FLATTRADE_LOGIN_CALLBACK_INVALID");
        Instant expiry = nextReset(clock.instant());
        var session = pi.exchange(key, secret, code, client);
        if (!clock.instant().isBefore(expiry))
            throw failure("FLATTRADE_DAILY_RESET_WINDOW");
        connected = new Connected(owner, session, expiry);
    }

    public synchronized Status status(UUID owner) {
        Objects.requireNonNull(owner);
        expire();
        boolean active = configured() && connected != null && connected.owner().equals(owner);
        return new Status(configured(), active, active ? connected.expiry() : null, false);
    }

    public synchronized void disconnect(UUID owner) {
        Objects.requireNonNull(owner);
        if (pending != null && pending.owner().equals(owner)) pending = null;
        if (connected != null && connected.owner().equals(owner)) connected = null;
    }

    /** Sanitized result; provider token and raw response stay in this service. */
    public record DeliverySubmission(String outcome, String orderId, String code) {}

    /**
     * Internal adapter for the delivery coordinator, not a customer HTTP route.
     * Caller must own a new durable delivery claim and all execution gates.
     */
    public synchronized DeliverySubmission submitClaimedEtfDeliveryOnce(UUID owner,
            String exchange, String symbol, int quantity, java.math.BigDecimal limitPrice,
            String correlationTag) {
        Objects.requireNonNull(owner);
        requireReady();
        expire();
        if (connected == null || !connected.owner().equals(owner))
            throw failure("FLATTRADE_NOT_CONNECTED");
        var result = pi.submitEtfDelivery(connected.session(), exchange, symbol,
            quantity, limitPrice, correlationTag);
        return new DeliverySubmission(result.state().name(), result.brokerOrderId(),
            "FLATTRADE_" + result.state().name());
    }

    public synchronized JsonNode read(UUID owner, FlattradePiClient.AccountRead kind) {
        Objects.requireNonNull(owner);
        requireReady();
        expire();
        if (connected == null || !connected.owner().equals(owner))
            throw failure("FLATTRADE_NOT_CONNECTED");
        return pi.read(connected.session(), kind);
    }
}
