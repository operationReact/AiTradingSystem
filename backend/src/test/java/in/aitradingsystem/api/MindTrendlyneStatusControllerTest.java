package in.aitradingsystem.api;

import in.aitradingsystem.provider.trendlyne.TrendlynePersonalQuotaGateway;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindTrendlyneStatusControllerTest {
    @Test void statusIsAdminOnlyAndReadOnly() throws Exception {
        var method = MindTrendlyneStatusController.class.getMethod("status");
        assertEquals("hasRole('ADMIN')",method.getAnnotation(PreAuthorize.class).value());
        assertArrayEquals(new String[]{"/api/admin/mind/trendlyne/status"},
            method.getAnnotation(GetMapping.class).value());
        var gateway = mock(TrendlynePersonalQuotaGateway.class);
        var status = new TrendlynePersonalQuotaGateway.Status(false,"PRO",0,0,0,0,0,
            "DISABLED",false,"MINTTICK_LOCAL_ROLLING");
        when(gateway.status()).thenReturn(status);
        var result = new MindTrendlyneStatusController(gateway).status();
        assertEquals(200,result.getStatusCode().value());
        assertEquals("no-store",result.getHeaders().getCacheControl());
        assertEquals(status,result.getBody());
        verify(gateway).status();
        verifyNoMoreInteractions(gateway);
    }
}
