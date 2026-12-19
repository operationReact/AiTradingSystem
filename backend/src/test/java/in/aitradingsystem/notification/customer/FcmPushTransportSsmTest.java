package in.aitradingsystem.notification.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.ServiceAccountCredentials;
import java.io.IOException;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.GetParameterResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FcmPushTransportSsmTest {
    private final ObjectMapper json = new ObjectMapper();
    private final SsmClient client = mock(SsmClient.class);

    private void respond(ParameterType type, String value) {
        when(client.getParameter(any(GetParameterRequest.class))).thenReturn(
            GetParameterResponse.builder().parameter(Parameter.builder()
                .name(FcmPushTransport.SSM_PARAMETER).type(type).value(value).build()).build());
    }

    @Test
    void readsOnlyExactEncryptedParameterAndScopesCredential() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(
            generator.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        respond(ParameterType.SECURE_STRING, json.writeValueAsString(Map.of(
            "type", "service_account", "project_id", "minttick", "private_key_id", "unit-test",
            "private_key", pem, "client_email", "test@minttick.iam.gserviceaccount.com",
            "client_id", "123456", "token_uri", "https://oauth2.googleapis.com/token")));
        var credentials = FcmPushTransport.readSsmCredentials(client, json, "minttick");
        assertThat(credentials).isInstanceOf(ServiceAccountCredentials.class);
        assertThat(((ServiceAccountCredentials) credentials).getScopes())
            .containsExactly("https://www.googleapis.com/auth/firebase.messaging");
        var captor = ArgumentCaptor.forClass(GetParameterRequest.class);
        verify(client).getParameter(captor.capture());
        assertThat(captor.getValue().name()).isEqualTo(FcmPushTransport.SSM_PARAMETER);
        assertThat(captor.getValue().withDecryption()).isTrue();
    }

    @Test
    void rejectsPlaintextAndWrongProjectOrTokenEndpoint() throws Exception {
        respond(ParameterType.STRING, "{}");
        assertThatThrownBy(() -> FcmPushTransport.readSsmCredentials(client, json, "minttick"))
            .isInstanceOf(IOException.class);
        respond(ParameterType.SECURE_STRING, "{\"type\":\"service_account\",\"project_id\":\"other\",\"token_uri\":\"https://oauth2.googleapis.com/token\"}");
        assertThatThrownBy(() -> FcmPushTransport.readSsmCredentials(client, json, "minttick"))
            .isInstanceOf(IOException.class);
        respond(ParameterType.SECURE_STRING, "{\"type\":\"service_account\",\"project_id\":\"minttick\",\"token_uri\":\"https://example.com/token\"}");
        assertThatThrownBy(() -> FcmPushTransport.readSsmCredentials(client, json, "minttick"))
            .isInstanceOf(IOException.class);
    }
}
