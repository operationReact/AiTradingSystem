package in.aitradingsystem.provider.flattrade;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParametersRequest;
import software.amazon.awssdk.services.ssm.model.GetParametersResponse;
import software.amazon.awssdk.services.ssm.model.ParameterType;

/** Exact-name, backend-only SSM credential resolver. Never log provider errors or values. */
final class FlattradeSsmCredentials {
    static final String KEY = "/minttick/prod/flattrade/api-key";
    static final String SECRET = "/minttick/prod/flattrade/api-secret";
    static final String CLIENT_ID = "/minttick/prod/flattrade/client-id";
    private static final List<String> NAMES = List.of(KEY, SECRET, CLIENT_ID);
    record Credentials(String key, String secret, String clientId) {
        @Override public String toString() { return "FlattradeCredentials[redacted]"; }
    }
    private static final Credentials EMPTY = new Credentials("", "", "");

    static Credentials resolve(boolean enabled, boolean useSsm, String key, String secret, String clientId) {
        if (!enabled) return EMPTY;
        if (!useSsm) return new Credentials(key, secret, clientId);
        try (SsmClient client = SsmClient.builder()
                .region(Region.AP_SOUTH_1)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(12)))
                .build()) {
            return read(client);
        } catch (RuntimeException ex) {
            return EMPTY;
        }
    }

    static Credentials read(SsmClient client) {
        try {
            return validate(client.getParameters(GetParametersRequest.builder()
                .names(NAMES).withDecryption(true).build()));
        } catch (RuntimeException ex) {
            return EMPTY;
        }
    }

    static Credentials validate(GetParametersResponse response) {
        if (response == null || response.parameters().size() != 3
                || !response.invalidParameters().isEmpty()) return EMPTY;
        Map<String, String> values = new HashMap<>();
        for (var parameter : response.parameters()) {
            if (parameter == null || !NAMES.contains(parameter.name())
                    || parameter.type() != ParameterType.SECURE_STRING
                    || parameter.value() == null || parameter.value().isBlank()
                    || values.putIfAbsent(parameter.name(), parameter.value()) != null)
                return EMPTY;
        }
        String key = values.get(KEY), secret = values.get(SECRET), clientId = values.get(CLIENT_ID);
        if (key == null || secret == null || key.length() > 1024 || secret.length() > 4096
                || clientId == null || !clientId.matches("[A-Za-z0-9_-]{1,128}"))
            return EMPTY;
        return new Credentials(key, secret, clientId);
    }
}
