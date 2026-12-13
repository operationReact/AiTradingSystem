package in.aitradingsystem.provider.flattrade;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ssm.model.GetParametersResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeSsmCredentialsTest {
    private static Parameter encrypted(String name, String value) {
        return Parameter.builder().name(name).type(ParameterType.SECURE_STRING).value(value).build();
    }

    private static GetParametersResponse response(Parameter... params) {
        return GetParametersResponse.builder().parameters(params).build();
    }

    @Test void exactEncryptedTripleIsAcceptedAndRedacted() {
        var c = FlattradeSsmCredentials.validate(response(
            encrypted(FlattradeSsmCredentials.SECRET, "synthetic-secret"),
            encrypted(FlattradeSsmCredentials.CLIENT_ID, "synthetic-UCC"),
            encrypted(FlattradeSsmCredentials.KEY, "synthetic-key")));
        assertEquals("synthetic-key", c.key());
        assertEquals("synthetic-secret", c.secret());
        assertEquals("synthetic-UCC", c.clientId());
        assertFalse(c.toString().contains("synthetic"));
    }

    @Test void missingDuplicatePlaintextUnexpectedAndMalformedClientFailClosed() {
        var key = encrypted(FlattradeSsmCredentials.KEY, "test-key");
        var secret = encrypted(FlattradeSsmCredentials.SECRET, "test-secret");
        var client = encrypted(FlattradeSsmCredentials.CLIENT_ID, "ABC123");
        var bad = java.util.List.of(
            response(key, secret),
            response(key, secret, key),
            response(key, secret, Parameter.builder().name(FlattradeSsmCredentials.CLIENT_ID)
                .type(ParameterType.STRING).value("ABC123").build()),
            response(key, secret, encrypted("/unexpected", "ABC123")),
            response(key, secret, encrypted(FlattradeSsmCredentials.CLIENT_ID, "bad id")),
            response(key, encrypted(FlattradeSsmCredentials.SECRET, " "), client),
            GetParametersResponse.builder().parameters(key, secret, client)
                .invalidParameters(FlattradeSsmCredentials.CLIENT_ID).build());
        for (var raw : bad) {
            var c = FlattradeSsmCredentials.validate(raw);
            assertTrue(c.key().isEmpty());
            assertTrue(c.secret().isEmpty());
            assertTrue(c.clientId().isEmpty());
        }
    }

    @Test void disabledModeNeverLoadsCredentials() {
        var c = FlattradeSsmCredentials.resolve(false, true, "test-key", "test-secret", "ABC123");
        assertTrue(c.key().isEmpty());
        assertTrue(c.secret().isEmpty());
        assertTrue(c.clientId().isEmpty());
    }

    @Test void explicitlySelectedEnvironmentModeStillSupportsLocalTesting() {
        var c = FlattradeSsmCredentials.resolve(true, false, "test-key", "test-secret", "ABC123");
        assertEquals("ABC123", c.clientId());
    }
}
