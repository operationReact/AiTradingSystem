package in.aitradingsystem.provider.flattrade;

import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Owner-authenticated session entry points; no order mutation route. */
@RestController
@RequestMapping("/api/customer/brokers/flattrade")
public class FlattradeOwnerController {
    private static final Logger LOG = LoggerFactory.getLogger(FlattradeOwnerController.class);
    private static final Set<String> CALLBACK_FAILURES = Set.of(
        "FLATTRADE_NOT_CONFIGURED", "FLATTRADE_DAILY_RESET_WINDOW",
        "FLATTRADE_LOGIN_STATE_INVALID", "FLATTRADE_LOGIN_CALLBACK_INVALID",
        "FLATTRADE_INVALID_INPUT", "FLATTRADE_INVALID_RESPONSE",
        "FLATTRADE_AUTH_REJECTED", "FLATTRADE_AUTH_ACCOUNT_MISMATCH",
        "FLATTRADE_AUTH_TOKEN_INVALID", "FLATTRADE_HTTP_REJECTED",
        "FLATTRADE_AUTH_IP_REJECTED", "FLATTRADE_AUTH_UNDERTAKING_REQUIRED",
        "FLATTRADE_AUTH_REQUEST_CODE_REJECTED", "FLATTRADE_AUTH_SECRET_REJECTED",
        "FLATTRADE_AUTH_KEY_REJECTED", "FLATTRADE_AUTH_ACCESS_RESTRICTED",
        "FLATTRADE_SESSION_STORE_UNAVAILABLE", "FLATTRADE_READ_REJECTED",
        "FLATTRADE_TRANSPORT_UNAVAILABLE", "FLATTRADE_TRANSPORT_INTERRUPTED");
    private static final String PATH = "/api/customer/brokers/flattrade";
    private static final String COOKIE = "__Secure-minttick-flattrade";
    private final FlattradeOwnerSession session;
    private final CustomerIdentityStore identities;
    private final String ownerSubject;

    public FlattradeOwnerController(FlattradeOwnerSession session, CustomerIdentityStore identities,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject) {
        this.session = session;
        this.identities = identities;
        this.ownerSubject = ownerSubject;
    }

    @GetMapping("/status")
    public ResponseEntity<FlattradeOwnerSession.Status> status(Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session.status(owner(auth)));
    }

    @GetMapping("/funds")
    public ResponseEntity<com.fasterxml.jackson.databind.JsonNode> funds(Authentication auth) {
        return accountRead(auth, FlattradePiClient.AccountRead.FUNDS);
    }

    @GetMapping("/holdings")
    public ResponseEntity<com.fasterxml.jackson.databind.JsonNode> holdings(Authentication auth) {
        return accountRead(auth, FlattradePiClient.AccountRead.HOLDINGS);
    }

    @GetMapping("/positions")
    public ResponseEntity<com.fasterxml.jackson.databind.JsonNode> positions(Authentication auth) {
        return accountRead(auth, FlattradePiClient.AccountRead.POSITIONS);
    }

    @GetMapping("/orders")
    public ResponseEntity<com.fasterxml.jackson.databind.JsonNode> orders(Authentication auth) {
        return accountRead(auth, FlattradePiClient.AccountRead.ORDERS);
    }

    @GetMapping("/trades")
    public ResponseEntity<com.fasterxml.jackson.databind.JsonNode> trades(Authentication auth) {
        return accountRead(auth, FlattradePiClient.AccountRead.TRADES);
    }

    private ResponseEntity<com.fasterxml.jackson.databind.JsonNode> accountRead(
            Authentication auth, FlattradePiClient.AccountRead kind) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(FlattradeAccountView.project(kind, session.read(owner(auth), kind)));
    }

    @PostMapping("/start")
    public ResponseEntity<Map<String,String>> start(Authentication auth) {
        var launch = session.start(owner(auth));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Map.of("launchPath", PATH + "/launch?ticket=" + launch.ticket()));
    }

    @PostMapping("/disconnect")
    public ResponseEntity<Void> disconnect(Authentication auth) {
        session.disconnect(owner(auth));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/launch")
    public ResponseEntity<Void> launch(@RequestParam("ticket") String ticket) {
        var launch = session.openBrowser(ticket);
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(launch.authorizationUrl())
            .cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
            .header(HttpHeaders.SET_COOKIE, cookie(launch.cookie(), Duration.ofMinutes(5)).toString())
            .build();
    }

    @GetMapping("/callback")
    public ResponseEntity<String> callback(
            @CookieValue(name=COOKIE, required=false) String cookie,
            @RequestParam(name="request_code", required=false) String code) {
        try {
            session.complete(cookie, code);
            LOG.info("flattrade_callback result=CONNECTED");
            return callbackResponse(HttpStatus.OK, "Flattrade connected. Return to MintTick.");
        } catch (FlattradePiClient.ProviderFailure ex) {
            String reason = callbackFailureCode(ex.getMessage());
            LOG.warn("flattrade_callback result={}", reason);
            return callbackResponse(HttpStatus.BAD_REQUEST, "Flattrade connection failed. Return to MintTick and reconnect.");
        }
    }

    static String callbackFailureCode(String reason) {
        return reason != null && CALLBACK_FAILURES.contains(reason)
            ? reason : "FLATTRADE_CALLBACK_UNCLASSIFIED";
    }

    private static ResponseEntity<String> callbackResponse(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_PLAIN)
            .cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
            .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).body(message);
    }

    private static ResponseCookie cookie(String value, Duration age) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(true)
            .sameSite("Lax").path(PATH + "/callback").maxAge(age).build();
    }

    @ExceptionHandler(FlattradePiClient.ProviderFailure.class)
    public ResponseEntity<Map<String,String>> rejected(FlattradePiClient.ProviderFailure ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .body(Map.of("code", ex.getMessage()));
    }

    private UUID owner(Authentication auth) {
        if (ownerSubject.isBlank() || !(auth instanceof JwtAuthenticationToken jwt)
                || !ownerSubject.equals(jwt.getToken().getSubject())
                || jwt.getToken().getIssuer() == null
                || jwt.getAuthorities().stream().noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority())))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner access required");
        return identities.find("cognito", jwt.getToken().getIssuer().toString(), jwt.getToken().getSubject())
            .filter(a -> "ACTIVE".equals(a.status()) && "CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner access required"));
    }
}
