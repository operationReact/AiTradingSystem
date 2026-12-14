package in.aitradingsystem.provider.trendlyne;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.GetParameterResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendlynePersonalResearchServiceTest {
    @Test void disabledServiceDoesNotReadSecrets() {
        SsmClient client = mock(SsmClient.class);
        assertEquals(TrendlynePersonalResearchService.State.DISABLED,
            new TrendlynePersonalResearchService(false).discover(client).state());
        verifyNoInteractions(client);
    }
    @Test void rejectsPlaintextParameterWithoutMakingProviderRequest() {
        SsmClient client = mock(SsmClient.class);
        var request = GetParameterRequest.builder().name(TrendlynePersonalResearchService.PARAMETER)
            .withDecryption(true).build();
        when(client.getParameter(request)).thenReturn(GetParameterResponse.builder()
            .parameter(Parameter.builder().name(TrendlynePersonalResearchService.PARAMETER)
            .type(ParameterType.STRING).value("not-a-real-secret").build()).build());
        assertEquals(TrendlynePersonalResearchService.State.SECRET_UNAVAILABLE,
            new TrendlynePersonalResearchService(true).discover(client).state());
        verify(client).getParameter(request);
    }
    @Test void returnsSanitizedStatusWhenParameterAccessFails() {
        SsmClient client = mock(SsmClient.class);
        when(client.getParameter(any(GetParameterRequest.class))).thenThrow(new IllegalStateException("synthetic error"));
        var outcome = new TrendlynePersonalResearchService(true).discover(client);
        assertEquals(TrendlynePersonalResearchService.State.SECRET_UNAVAILABLE, outcome.state());
        assertNull(outcome.catalog());
    }
}
