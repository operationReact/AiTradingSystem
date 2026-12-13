package in.aitradingsystem.provider.flattrade;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Single-instance owner session persistence, never exposed through an HTTP response. */
interface FlattradeSessionStore {
    record Stored(UUID owner, FlattradePiClient.Session session, Instant expiresAt) {
        @Override public String toString() { return "FlattradeStoredSession[redacted]"; }
    }

    Optional<Stored> load();
    void save(Stored stored);
    void clear(UUID owner);

    FlattradeSessionStore NONE = new FlattradeSessionStore() {
        public Optional<Stored> load() { return Optional.empty(); }
        public void save(Stored stored) {}
        public void clear(UUID owner) {}
    };
}
