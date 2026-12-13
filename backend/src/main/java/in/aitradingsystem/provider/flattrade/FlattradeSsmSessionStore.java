package in.aitradingsystem.provider.flattrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.*;

/** Exact-name SecureString storage. No secrets in logs, configuration or DTOs. */
final class FlattradeSsmSessionStore implements FlattradeSessionStore {
    static final String NAME = "/minttick/prod/flattrade/session";
    private final ObjectMapper mapper;

    FlattradeSsmSessionStore(ObjectMapper mapper) { this.mapper = mapper; }

    private SsmClient client() {
        return SsmClient.builder().region(Region.AP_SOUTH_1)
            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(3))).build();
    }

    @Override public Optional<Stored> load() {
        try (SsmClient ssm = client()) {
            return read(ssm);
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    private Optional<Stored> read(SsmClient ssm) {
        try {
            var p = ssm.getParameter(GetParameterRequest.builder()
                .name(NAME).withDecryption(true).build()).parameter();
            if (p == null || p.type() != ParameterType.SECURE_STRING
                    || !NAME.equals(p.name()) || p.value() == null) throw unavailable();
            var node = mapper.readTree(p.value());
            if (node == null || !node.isObject() || node.size() != 4) throw unavailable();
            for (String key : new String[]{"owner","client","token","expiresAt"})
                if (!node.path(key).isTextual()) throw unavailable();
            return Optional.of(new Stored(UUID.fromString(node.path("owner").asText()),
                new FlattradePiClient.Session(node.path("client").asText(), node.path("token").asText()),
                Instant.parse(node.path("expiresAt").asText())));
        } catch (ParameterNotFoundException ex) {
            return Optional.empty();
        } catch (Exception ex) {
            throw unavailable();
        }
    }

    @Override public void save(Stored stored) {
        try (SsmClient ssm = client()) {
            String value = mapper.createObjectNode().put("owner", stored.owner().toString())
                .put("client", stored.session().client()).put("token", stored.session().token())
                .put("expiresAt", stored.expiresAt().toString()).toString();
            if (value.getBytes(StandardCharsets.UTF_8).length > 4096) throw unavailable();
            ssm.putParameter(PutParameterRequest.builder().name(NAME).value(value)
                .type(ParameterType.SECURE_STRING).overwrite(true).build());
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    @Override public void clear(UUID owner) {
        try (SsmClient ssm = client()) {
            if (read(ssm).filter(saved -> owner.equals(saved.owner())).isPresent()) {
                ssm.deleteParameter(DeleteParameterRequest.builder().name(NAME).build());
            }
        } catch (ParameterNotFoundException ignored) {
            // Already absent.
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    private static FlattradePiClient.ProviderFailure unavailable() {
        return new FlattradePiClient.ProviderFailure("FLATTRADE_SESSION_STORE_UNAVAILABLE");
    }
}
