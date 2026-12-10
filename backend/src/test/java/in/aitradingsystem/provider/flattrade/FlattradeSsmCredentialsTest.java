package in.aitradingsystem.provider.flattrade;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ssm.model.GetParametersResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import static org.junit.jupiter.api.Assertions.*;

class FlattradeSsmCredentialsTest {
    private static Parameter parameter(String name, ParameterType type, String value) {
        return Parameter.builder().name(name).type(type).value(value).build();
    }

    @Test void exactEncryptedPairIsAcceptedAndRedacted() {
        var response = GetParametersResponse.builder().parameters(
            parameter(FlattradeSsmCredentials.SECRET, ParameterType.SECURE_STRING, "synthetic-secret"),
            parameter(FlattradeSsmCredentials.KEY, ParameterType.SECURE_STRING, "synthetic-key")).build();
        var c = FlattradeSsmCredentials.validate(response);
        assertEquals("synthetic-key", c.key());
        assertEquals("synthetic-secret", c.secret());
        assertFalse(c.toString().contains("synthetic"));
    }

    @Test void missingDuplicatePlaintextAndUnexpectedNamesFailClosed() {
        var key = parameter(FlattradeSsmCredentials.KEY, ParameterType.SECURE_STRING, "test-key");
        var bad = java.util.List.of(
            GetParametersResponse.builder().parameters(key).build(),
            GetParametersResponse.builder().parameters(key, key).build(),
            GetParametersResponse.builder().parameters(key,
                parameter(FlattradeSsmCredentials.SECRET, ParameterType.STRING, "test-secret")).build(),
            GetParametersResponse.builder().parameters(key,
                parameter("/unexpected", ParameterType.SECURE_STRING, "test-secret")).build(),
            GetParametersResponse.builder().parameters(key,
                parameter(FlattradeSsmCredentials.SECRET, ParameterType.SECURE_STRING, " ")).build());
        for (var response : bad) {
            var c = FlattradeSsmCredentials.validate(response);
            assertTrue(c.key().isEmpty());
            assertTrue(c.secret().isEmpty());
        }
    }

    @Test void disabledModeNeverLoadsCredentials() {
        var c = FlattradeSsmCredentials.resolve(false, true, "test-key", "test-secret");
        assertTrue(c.key().isEmpty());
        assertTrue(c.secret().isEmpty());
    }
}
