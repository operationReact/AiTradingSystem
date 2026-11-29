package in.aitradingsystem.provider.angelone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.instrument.Instrument;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Customer-scoped broker sessions with customer-facing account reads.
 *
 * <p>Only the customer's API key and a short-lived broker JWT are retained
 * in process memory, keyed by authenticated MintTick user UUID. Never stores
 * login PIN, current TOTP, TOTP seed, refresh token, or credentials in the DB.
 * Restart and IST midnight revoke the session. The private one-shot order
 * transport is not a customer API and has no execution coordinator wired.
 *
 * <p>A future multi-instance deployment must replace this local session store
 * with a purpose-built secure session service before exposing multiple replicas.
 */
@Service
public class CustomerAngelOneSessionService {
    private static final ZoneId BROKER_ZONE = ZoneId.of("Asia/Kolkata");
    private final ConcurrentHashMap<UUID, BrokerSession> sessions = new ConcurrentHashMap<>();
    /** Sanitized, in-memory diagnostics per customer. Never holds tokens or secrets. */
    private final ConcurrentHashMap<UUID, Diagnostics> diagnostics = new ConcurrentHashMap<>();
    private final AngelOneApiClient api;
    private final AngelOneRateLimiter limiter;
    private final Clock clock;
    private final AuditService audit;
    private static final org.slf4j.Logger LOG =
        org.slf4j.LoggerFactory.getLogger(CustomerAngelOneSessionService.class);

    @org.springframework.beans.factory.annotation.Autowired
    public CustomerAngelOneSessionService(AngelOneApiClient api, AngelOneRateLimiter limiter,
                                          AuditService audit) {
        this(api, limiter, Clock.systemUTC(), audit);
    }

    public CustomerAngelOneSessionService(AngelOneApiClient api, AngelOneRateLimiter limiter) {
        this(api, limiter, Clock.systemUTC(), null);
    }

    CustomerAngelOneSessionService(AngelOneApiClient api, AngelOneRateLimiter limiter, Clock clock) {
        this(api, limiter, clock, null);
    }

    CustomerAngelOneSessionService(AngelOneApiClient api, AngelOneRateLimiter limiter, Clock clock,
                                   AuditService audit) {
        this.api = api;
        this.limiter = limiter;
        this.clock = clock;
        this.audit = audit;
    }

    /**
     * Sanitized audit trail. Details carry only stable codes and the broker name:
     * never PINs, TOTP, API keys, client secrets, or JWT/feed tokens. Audit failures
     * are logged by event name only and never interrupt a broker flow.
     */
    void audit(String eventType, UUID userId, String code) {
        if (audit == null) return;
        try {
            audit.record(eventType, "BROKER_SESSION", userId == null ? "unknown" : userId.toString(),
                Map.of("broker", "ANGEL_ONE", "code", code == null ? "NONE" : code));
        } catch (RuntimeException ex) {
            LOG.warn("broker audit write failed event={}", eventType);
        }
    }

    public record ConnectionStatus(boolean connected, String broker, String clientCodeMasked,
                                   Instant expiresAt, boolean orderExecutionEnabled) {}

    /** Sanitized session diagnostics. Contains only timestamps and stable failure codes. */
    public record Diagnostics(Instant lastSuccessfulConnectionAt, Instant lastSuccessfulBrokerResponseAt,
                              String lastFailureCode, Instant lastFailureAt, String lastEndReason,
                              Instant lastEndedAt) {
        static final Diagnostics NONE = new Diagnostics(null, null, null, null, null, null);
    }

    /** Session expiry, from the in-memory session only; never a credential. */
    public enum ExpiryStatus { ACTIVE, EXPIRING_SOON, EXPIRED, NOT_CONNECTED }

    public record DiagnosticsView(boolean connected, ExpiryStatus expiryStatus, Instant expiresAt,
                                  Instant lastSuccessfulConnectionAt,
                                  Instant lastSuccessfulBrokerResponseAt,
                                  String lastFailureCode, Instant lastFailureAt,
                                  String lastEndReason, Instant lastEndedAt) {}

    public record BrokerRead(String provider, Instant fetchedAt, JsonNode data) {}
    public record OrderSubmission(String outcome, String orderId, String code) {}

    private record BrokerSession(String apiKey, String clientCode, String jwt,
                                 String feedToken, Instant expiresAt) {
        @Override public String toString() { return "BrokerSession[redacted]"; }
    }

    public ConnectionStatus connect(UUID userId, String apiKey, String clientCode, String pin, String totp) {
        if (apiKey == null || apiKey.isBlank() || apiKey.length() > 256
                || clientCode == null || !clientCode.matches("(?i)[a-z0-9]{4,20}")
                || pin == null || !pin.matches("[0-9]{4,8}")
                || totp == null || !totp.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("Valid Angel One API key, client code, PIN and current TOTP required");
        }
        String code = clientCode.trim().toUpperCase(Locale.ROOT);
        try {
            // Apply the provider's login pace to every individual customer's attempt.
            limiter.acquire(AngelOneRateLimiter.Category.AUTH);
            AngelOneApiClient.LoginTokens tokens = api.customerLogin(apiKey, code, pin, totp);
            JsonNode profile = api.customerProfile(apiKey, tokens.jwtToken());
            String verifiedClient = profile.hasNonNull("clientcode") ? profile.get("clientcode").asText()
                    : profile.hasNonNull("clientCode") ? profile.get("clientCode").asText() : "";
            if (!code.equalsIgnoreCase(verifiedClient)) {
                throw new AngelOneException(AngelOneException.Kind.REJECTED, "PROFILE_MISMATCH",
                    "Angel One verified profile did not match the requested account");
            }
            Instant now = clock.instant();
            Instant midnight = ZonedDateTime.ofInstant(now, BROKER_ZONE)
                .toLocalDate().plusDays(1).atStartOfDay(BROKER_ZONE).toInstant();
            // Never assume the broker session is valid for the full trading day.
            Instant boundedExpiry = now.plusSeconds(3 * 60 * 60);
            Instant expires = midnight.isBefore(boundedExpiry) ? midnight : boundedExpiry;
            sessions.put(userId, new BrokerSession(apiKey, code, tokens.jwtToken(), tokens.feedToken(), expires));
            diagnostics.compute(userId, (k, d) -> new Diagnostics(now,
                d == null ? null : d.lastSuccessfulBrokerResponseAt(),
                null, null, null, null));
            audit("ANGEL_ONE_CONNECTED", userId, "OK");
            return status(userId);
        } catch (AngelOneException ex) {
            recordFailure(userId, ex.code());
            audit("ANGEL_ONE_CONNECT_FAILED", userId, ex.code());
            throw ex;
        }
    }

    /** Records only a stable provider failure code; never the provider's message or any secret. */
    private void recordFailure(UUID userId, String code) {
        String safe = code == null || !code.matches("[A-Z0-9_]{1,64}") ? "UNKNOWN" : code;
        Instant now = clock.instant();
        diagnostics.compute(userId, (k, d) -> new Diagnostics(
            d == null ? null : d.lastSuccessfulConnectionAt(),
            d == null ? null : d.lastSuccessfulBrokerResponseAt(),
            safe, now,
            d == null ? null : d.lastEndReason(),
            d == null ? null : d.lastEndedAt()));
    }

    private void recordEnd(UUID userId, String reason) {
        Instant now = clock.instant();
        diagnostics.compute(userId, (k, d) -> new Diagnostics(
            d == null ? null : d.lastSuccessfulConnectionAt(),
            d == null ? null : d.lastSuccessfulBrokerResponseAt(),
            d == null ? null : d.lastFailureCode(),
            d == null ? null : d.lastFailureAt(),
            reason, now));
        audit("ANGEL_ONE_SESSION_" + reason, userId, reason);
    }

    /** Customer-scoped, sanitized diagnostics for the authenticated user only. */
    public DiagnosticsView diagnostics(UUID userId) {
        BrokerSession session = current(userId);
        Diagnostics d = diagnostics.getOrDefault(userId, Diagnostics.NONE);
        Instant now = clock.instant();
        ExpiryStatus expiry;
        Instant expiresAt = session == null ? null : session.expiresAt();
        if (session != null) {
            expiry = expiresAt.isBefore(now.plusSeconds(15 * 60)) ? ExpiryStatus.EXPIRING_SOON : ExpiryStatus.ACTIVE;
        } else if ("EXPIRED".equals(d.lastEndReason())) {
            expiry = ExpiryStatus.EXPIRED;
        } else {
            expiry = ExpiryStatus.NOT_CONNECTED;
        }
        return new DiagnosticsView(session != null, expiry, expiresAt,
            d.lastSuccessfulConnectionAt(), d.lastSuccessfulBrokerResponseAt(),
            d.lastFailureCode(), d.lastFailureAt(), d.lastEndReason(), d.lastEndedAt());
    }

    public ConnectionStatus status(UUID userId) {
        BrokerSession session = current(userId);
        if (session == null) {
            return new ConnectionStatus(false, "ANGEL_ONE", null, null, false);
        }
        String code = session.clientCode();
        String suffix = code.substring(Math.max(0, code.length() - 3));
        return new ConnectionStatus(true, "ANGEL_ONE", "***" + suffix, session.expiresAt(), false);
    }

    /**
     * Only the server-side read-only streaming service can receive these values.
     * No token is serialized in customer APIs, logs, or diagnostics.
     */
    record StreamCredentials(String apiKey, String clientCode, String jwt,
                             String feedToken, Instant expiresAt) {
        @Override public String toString() { return "StreamCredentials[redacted]"; }
    }

    StreamCredentials credentialsForStream(UUID userId) {
        BrokerSession s = current(userId);
        if (s == null || s.feedToken() == null || s.feedToken().isBlank()) {
            return null;
        }
        return new StreamCredentials(s.apiKey(), s.clientCode(), s.jwt(),
                s.feedToken(), s.expiresAt());
    }

    public void disconnect(UUID userId) {
        if (sessions.remove(userId) != null) {
            recordEnd(userId, "DISCONNECTED");
        }
    }

    public BrokerRead funds(UUID userId) {
        return read(userId, AngelOneRateLimiter.Category.ACCOUNT_FUNDS, api::customerFunds);
    }

    public BrokerRead holdings(UUID userId) {
        return read(userId, AngelOneRateLimiter.Category.ACCOUNT_PORTFOLIO, api::customerHoldings);
    }

    public BrokerRead positions(UUID userId) {
        return read(userId, AngelOneRateLimiter.Category.ACCOUNT_PORTFOLIO, api::customerPositions);
    }

    public BrokerRead orders(UUID userId) {
        return read(userId, AngelOneRateLimiter.Category.ACCOUNT_PORTFOLIO, api::customerOrders);
    }

    /**
     * Customer-session transport for one already approved intraday LIMIT
     * order. Only an internal coordinator may call this after committing a
     * durable order claim and passing policy, consent, quote and risk checks.
     */
    public OrderSubmission submitVerifiedIntradayLimitOnce(UUID userId,
            ObjectNode verifiedPayload) {
        BrokerSession session = current(userId);
        if (session == null) {
            return new OrderSubmission("REJECTED", null, "ANGEL_ONE_SESSION_MISSING");
        }
        if (!validIntradayPayload(verifiedPayload)) {
            return new OrderSubmission("REJECTED", null, "ANGEL_ONE_INVALID_ORDER");
        }
        try {
            limiter.acquire(AngelOneRateLimiter.Category.ACCOUNT_PORTFOLIO);
        } catch (AngelOneException limited) {
            if (limited.kind() == AngelOneException.Kind.RATE_LIMITED) {
                return new OrderSubmission("REJECTED", null, "ANGEL_ONE_ORDER_RATE_LIMITED");
            }
            throw limited;
        }
        try {
            JsonNode data = api.postInternalApprovedLimitOrder(
                session.apiKey(), session.jwt(), verifiedPayload);
            JsonNode brokerOrder = data.path("orderid");
            if (brokerOrder.isTextual()
                    && brokerOrder.asText().matches("[A-Za-z0-9_-]{1,64}")) {
                return new OrderSubmission("ACKNOWLEDGED", brokerOrder.asText(),
                    "ANGEL_ONE_ORDER_ACK");
            }
            return new OrderSubmission("UNKNOWN", null,
                "ANGEL_ONE_ORDER_ACK_UNCERTAIN");
        } catch (AngelOneException failure) {
            if (failure.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                sessions.remove(userId, session);
                return new OrderSubmission("REJECTED", null,
                    "ANGEL_ONE_SESSION_EXPIRED");
            }
            if (failure.kind() == AngelOneException.Kind.REJECTED) {
                return new OrderSubmission("REJECTED", null,
                    "ANGEL_ONE_BROKER_REJECTED");
            }
            // Network, provider rate-limit, 408 and 5xx outcomes may be
            // accepted-but-unacknowledged. The coordinator must reconcile.
            return new OrderSubmission("UNKNOWN", null,
                "ANGEL_ONE_ORDER_STATUS_UNKNOWN");
        } catch (RuntimeException uncertain) {
            return new OrderSubmission("UNKNOWN", null,
                "ANGEL_ONE_ORDER_STATUS_UNKNOWN");
        }
    }

    private static boolean validIntradayPayload(ObjectNode payload) {
        if (payload == null
                || !"NORMAL".equals(payload.path("variety").asText())
                || !"LIMIT".equals(payload.path("ordertype").asText())
                || !"INTRADAY".equals(payload.path("producttype").asText())
                || !"DAY".equals(payload.path("duration").asText())
                || !Set.of("NSE", "BSE").contains(payload.path("exchange").asText())
                || !Set.of("BUY", "SELL").contains(payload.path("transactiontype").asText())
                || !payload.path("symboltoken").asText("").matches("[0-9]{1,32}")
                || !payload.path("ordertag").asText("").matches("[A-Za-z0-9_-]{1,19}")) {
            return false;
        }
        try {
            String rawQuantity = payload.path("quantity").asText("");
            String rawPrice = payload.path("price").asText("");
            if (!rawQuantity.matches("[1-9][0-9]{0,4}")
                    || !rawPrice.matches("[0-9]{1,8}(?:\\.[0-9]{1,2})?")) {
                return false;
            }
            int quantity = Integer.parseInt(rawQuantity);
            java.math.BigDecimal price = new java.math.BigDecimal(rawPrice);
            return quantity >= 1 && quantity <= 10000 && price.signum() > 0
                && price.scale() <= 2
                && price.compareTo(new java.math.BigDecimal("10000000")) <= 0;
        } catch (NumberFormatException malformed) {
            return false;
        }
    }

    /** On-demand LTP using only this user's own verified and unexpired broker session. */
    public BigDecimal quote(UUID userId, Instrument instrument) {
        BrokerSession session = current(userId);
        if (session == null) throw new BrokerConnectionRequiredException();
        limiter.acquire(AngelOneRateLimiter.Category.MARKET_QUOTE);
        try {
            return api.customerLtp(session.apiKey(), session.jwt(), instrument.exchange(),
                instrument.tradingSymbol(), instrument.symbolToken());
        } catch (AngelOneException ex) {
            if (ex.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                sessions.remove(userId, session);
            }
            throw ex;
        }
    }

    /** On-demand FULL quote (OHLC, previous close, volume) for this user's verified session. */
    public AngelOneQuoteDetailParser.Detail quoteDetail(UUID userId, Instrument instrument) {
        BrokerSession session = current(userId);
        if (session == null) throw new BrokerConnectionRequiredException();
        limiter.acquire(AngelOneRateLimiter.Category.MARKET_QUOTE);
        try {
            JsonNode data = "NSE".equals(instrument.exchange())
                ? api.customerFullQuote(session.apiKey(), session.jwt(), instrument.symbolToken())
                : api.customerFullQuote(session.apiKey(), session.jwt(),
                    instrument.exchange(), instrument.symbolToken());
            return AngelOneQuoteDetailParser.parse(data, instrument, clock.instant());
        } catch (AngelOneException ex) {
            if (ex.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                sessions.remove(userId, session);
            }
            throw ex;
        }
    }

    /** Backward-compatible NSE-only batch for verified index and market overview reads. */
    public Map<String, AngelOneQuoteDetailParser.Detail> quoteDetailsBatch(UUID userId,
            List<AngelOneQuoteDetailParser.Expected> expected) {
        return quoteDetailsBatch(userId, "NSE", expected);
    }

    /** Explicit exchange-scoped FULL batch; responses are matched to exchange, token and symbol. */
    public Map<String, AngelOneQuoteDetailParser.Detail> quoteDetailsBatch(UUID userId, String exchange,
            List<AngelOneQuoteDetailParser.Expected> expected) {
        if (!"NSE".equals(exchange) && !"BSE".equals(exchange)) {
            throw new IllegalArgumentException("FULL batch exchange must be NSE or BSE");
        }
        BrokerSession session = current(userId);
        if (session == null) throw new BrokerConnectionRequiredException();
        limiter.acquire(AngelOneRateLimiter.Category.MARKET_QUOTE);
        try {
            List<String> tokens = expected.stream().map(AngelOneQuoteDetailParser.Expected::symbolToken).toList();
            JsonNode data = "NSE".equals(exchange)
                ? api.customerFullQuotes(session.apiKey(), session.jwt(), tokens)
                : api.customerFullQuotes(session.apiKey(), session.jwt(), exchange, tokens);
            return AngelOneQuoteDetailParser.parseBatch(exchange, data, expected, clock.instant());
        } catch (AngelOneException ex) {
            if (ex.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                sessions.remove(userId, session);
            }
            throw ex;
        }
    }

    /**
     * Read-only historical OHLCV under the existing verified session. The
     * application feed uses its reserved internal UUID, never a customer ID.
     * Historical request pacing is shared with the regular provider adapter.
     */
    public JsonNode historicalCandles(UUID userId, String exchange, String symbolToken,
                                      String interval, String fromDate, String toDate) {
        BrokerSession session = current(userId);
        if (session == null) throw new BrokerConnectionRequiredException();
        limiter.acquireForRecovery(AngelOneRateLimiter.Category.HISTORICAL_CANDLES);
        try {
            return api.customerCandles(session.apiKey(), session.jwt(), exchange,
                    symbolToken, interval, fromDate, toDate);
        } catch (AngelOneException ex) {
            if (ex.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                sessions.remove(userId, session);
            }
            throw ex;
        }
    }

    private BrokerRead read(UUID userId, AngelOneRateLimiter.Category category, AccountCall call) {
        BrokerSession session = current(userId);
        if (session == null) throw new BrokerConnectionRequiredException();
        limiter.acquire(category);
        try {
            JsonNode data = call.apply(session.apiKey(), session.jwt());
            Instant at = clock.instant();
            diagnostics.compute(userId, (k, d) -> new Diagnostics(
                d == null ? null : d.lastSuccessfulConnectionAt(), at,
                null, null, d == null ? null : d.lastEndReason(), d == null ? null : d.lastEndedAt()));
            return new BrokerRead("ANGEL_ONE", at, data);
        } catch (AngelOneException ex) {
            recordFailure(userId, ex.code());
            if (ex.kind() == AngelOneException.Kind.SESSION_EXPIRED) {
                audit("ANGEL_ONE_API_AUTH_FAILED", userId, ex.code());
                if (sessions.remove(userId, session)) recordEnd(userId, "EXPIRED");
            }
            throw ex;
        }
    }

    private BrokerSession current(UUID userId) {
        BrokerSession session = sessions.get(userId);
        if (session != null && !clock.instant().isBefore(session.expiresAt())) {
            if (sessions.remove(userId, session)) recordEnd(userId, "EXPIRED");
            return null;
        }
        return session;
    }

    @FunctionalInterface
    private interface AccountCall {
        JsonNode apply(String apiKey, String jwt);
    }

    public static final class BrokerConnectionRequiredException extends RuntimeException {}
}
