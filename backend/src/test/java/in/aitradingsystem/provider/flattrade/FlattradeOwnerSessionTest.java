package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeOwnerSessionTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final AtomicInteger exchanges = new AtomicInteger();
    private final ObjectMapper mapper = new ObjectMapper();
    private final MutableClock clock = new MutableClock();
    private final FlattradePiClient pi = new FlattradePiClient(mapper, (url, body) -> {
        if (url.contains("apitoken")) {
            exchanges.incrementAndGet();
            return "{\"status\":\"Ok\",\"client\":\"FZ123\",\"token\":\"private-token\"}";
        }
        return "{\"stat\":\"Ok\",\"cash\":\"100\"}";
    });
    private FlattradeOwnerSession service(boolean enabled) {
        return new FlattradeOwnerSession(pi, clock, enabled, "key", "secret", "FZ123");
    }

    @Test void disabledByDefaultNeverStarts() {
        var s = service(false);
        assertFalse(s.status(owner).configured());
        assertThrows(FlattradePiClient.ProviderFailure.class, () -> s.start(owner));
        assertEquals(0, exchanges.get());
    }

    @Test void browserBoundSingleUseAndOwnerOnlyReads() {
        var s = service(true);
        var launch = s.start(owner);
        var browser = s.openBrowser(launch.ticket());
        assertThrows(FlattradePiClient.ProviderFailure.class, () -> s.openBrowser(launch.ticket()));
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete("invalid", "code", "FZ123"));
        assertEquals(0, exchanges.get());
        s.complete(browser.cookie(), "code", "FZ123");
        assertTrue(s.status(owner).connected());
        assertFalse(s.status(owner).liveExecutionEnabled());
        assertFalse(s.status(other).connected());
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.read(other, FlattradePiClient.AccountRead.FUNDS));
        assertEquals("100", s.read(owner, FlattradePiClient.AccountRead.FUNDS).path("cash").asText());
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete(browser.cookie(), "code", "FZ123"));
        assertEquals(1, exchanges.get());
        s.disconnect(other);
        assertTrue(s.status(owner).connected());
        s.disconnect(owner);
        assertFalse(s.status(owner).connected());
    }

    @Test void documentedCodeOnlyCallbackBindsProviderAccount() {
        var s = service(true);
        var browser = s.openBrowser(s.start(owner).ticket());
        s.complete(browser.cookie(), "code");
        assertTrue(s.status(owner).connected());
        assertEquals(1, exchanges.get());
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete(browser.cookie(), "code"));
    }

    @Test void codeOnlyCallbackRejectsProviderAccountMismatch() {
        var wrong = new FlattradePiClient(mapper, (url, body) ->
            "{\"status\":\"Ok\",\"client\":\"OTHER\",\"token\":\"private-token\"}");
        var s = new FlattradeOwnerSession(wrong, clock, true, "key", "secret", "FZ123");
        var browser = s.openBrowser(s.start(owner).ticket());
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete(browser.cookie(), "code"));
        assertFalse(s.status(owner).connected());
    }

    @Test void wrongBrokerAccountConsumesAttemptWithoutExchange() {
        var s = service(true);
        var browser = s.openBrowser(s.start(owner).ticket());
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete(browser.cookie(), "code", "OTHER"));
        assertThrows(FlattradePiClient.ProviderFailure.class,
            () -> s.complete(browser.cookie(), "code", "FZ123"));
        assertEquals(0, exchanges.get());
    }

    @Test void expiresAtDailyResetAndRequiresFreshLoginAfterSix() {
        var s = service(true);
        var browser = s.openBrowser(s.start(owner).ticket());
        s.complete(browser.cookie(), "code", "FZ123");
        assertEquals(Instant.parse("2026-12-09T23:30:00Z"), s.status(owner).expiresAt());
        clock.now = Instant.parse("2026-12-09T23:30:00Z");
        assertFalse(s.status(owner).connected());
        assertThrows(FlattradePiClient.ProviderFailure.class, () -> s.start(owner));
        clock.now = Instant.parse("2026-12-10T00:30:00Z");
        assertNotNull(s.start(owner));
    }

    @Test void expiredAndReplacedLaunchCannotBeUsed() {
        var s = service(true);
        var launch = s.start(owner);
        var replacement = s.start(owner);
        assertThrows(FlattradePiClient.ProviderFailure.class, () -> s.openBrowser(launch.ticket()));
        clock.now = clock.now.plus(Duration.ofMinutes(5));
        assertThrows(FlattradePiClient.ProviderFailure.class, () -> s.openBrowser(replacement.ticket()));
        assertEquals(0, exchanges.get());
    }

    @Test void persistedSessionRestoresAfterRestartOnlyForSameOwner() {
        var store = new MemoryStore();
        var first = new FlattradeOwnerSession(pi, clock, true, "key", "secret", "FZ123", store);
        var browser = first.openBrowser(first.start(owner).ticket());
        first.complete(browser.cookie(), "code");
        var restarted = new FlattradeOwnerSession(pi, clock, true, "key", "secret", "FZ123", store);
        assertFalse(restarted.status(other).connected());
        assertTrue(restarted.status(owner).connected());
        assertEquals(1, exchanges.get());
        restarted.disconnect(owner);
        assertFalse(new FlattradeOwnerSession(pi, clock, true, "key", "secret", "FZ123", store)
            .status(owner).connected());
    }

    @Test void expiredOrRejectedPersistedSessionNeverReportsConnected() {
        var store = new MemoryStore();
        store.saved = new FlattradeSessionStore.Stored(owner,
            new FlattradePiClient.Session("FZ123", "private-token"), clock.instant());
        var expired = new FlattradeOwnerSession(pi, clock, true, "key", "secret", "FZ123", store);
        assertFalse(expired.status(owner).connected());
        store.saved = new FlattradeSessionStore.Stored(owner,
            new FlattradePiClient.Session("FZ123", "private-token"),
            FlattradeOwnerSession.nextReset(clock.instant()));
        var rejected = new FlattradePiClient(mapper, (url, body) -> "{\"stat\":\"Not_Ok\"}");
        assertFalse(new FlattradeOwnerSession(rejected, clock, true, "key", "secret", "FZ123", store)
            .status(owner).connected());
    }

    private static final class MemoryStore implements FlattradeSessionStore {
        Stored saved;
        public java.util.Optional<Stored> load() { return java.util.Optional.ofNullable(saved); }
        public void save(Stored stored) { saved = stored; }
        public void clear(UUID owner) { if (saved != null && owner.equals(saved.owner())) saved = null; }
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
