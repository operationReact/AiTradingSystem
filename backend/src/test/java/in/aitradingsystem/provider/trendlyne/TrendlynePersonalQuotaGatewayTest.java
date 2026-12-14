package in.aitradingsystem.provider.trendlyne;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendlynePersonalQuotaGatewayTest {
    private final TrendlyneQuotaLedger ledger = mock(TrendlyneQuotaLedger.class);
    @SuppressWarnings("unchecked")
    private final Supplier<String> endpoint = mock(Supplier.class);
    private final TrendlynePersonalQuotaGateway.Provider provider =
        mock(TrendlynePersonalQuotaGateway.Provider.class);
    private final TrendlyneQuotaLedger.Allocation cap =
        new TrendlyneQuotaLedger.Allocation(TrendlyneRequestPlanner.Plan.PRO,10,100);
    private final TrendlyneToolRequest request = TrendlyneToolRequest.searchEntities("INFY");
    private final String synthetic = "https://mcp.trendlyne.com/mcp/?token=synthetic_test_only_123456";
    private TrendlynePersonalQuotaGateway gateway(boolean enabled, TrendlyneQuotaLedger.Allocation a) {
        return new TrendlynePersonalQuotaGateway(ledger,enabled,a,endpoint,provider);
    }

    @Test void disabledAndZeroAllocationNeverReadCredentials() {
        assertEquals(TrendlynePersonalQuotaGateway.State.DISABLED,gateway(false,cap).execute(request).state());
        assertEquals(TrendlynePersonalQuotaGateway.State.NO_ALLOCATION,gateway(true,
            new TrendlyneQuotaLedger.Allocation(TrendlyneRequestPlanner.Plan.PRO,0,0)).execute(request).state());
        verifyNoInteractions(ledger,endpoint,provider);
    }
    @Test void deniedReservationNeverCallsProvider() {
        when(endpoint.get()).thenReturn(synthetic);
        when(ledger.reserve(cap)).thenReturn(new TrendlyneQuotaLedger.Reservation(false,10,10));
        assertEquals(TrendlynePersonalQuotaGateway.State.QUOTA_EXHAUSTED,gateway(true,cap).execute(request).state());
        verifyNoInteractions(provider);
    }
    @Test void ledgerFailureFailsClosed() {
        when(endpoint.get()).thenReturn(synthetic);
        when(ledger.reserve(cap)).thenThrow(new IllegalStateException("synthetic"));
        assertEquals(TrendlynePersonalQuotaGateway.State.LEDGER_UNAVAILABLE,gateway(true,cap).execute(request).state());
        verifyNoInteractions(provider);
    }
    @Test void acceptedReservationPrecedesExactlyOneProviderCall() {
        when(endpoint.get()).thenReturn(synthetic);
        when(ledger.reserve(cap)).thenReturn(new TrendlyneQuotaLedger.Reservation(true,1,1));
        var payload = new ObjectMapper().createObjectNode();
        var budget = new TrendlyneRequestPlanner.Budget(1,1,0);
        when(provider.call(synthetic,request,budget)).thenReturn(payload);
        assertEquals(TrendlynePersonalQuotaGateway.State.RECEIVED,gateway(true,cap).execute(request).state());
        var order = inOrder(ledger,provider);
        order.verify(ledger).reserve(cap);
        order.verify(provider).call(synthetic,request,budget);
        verifyNoMoreInteractions(ledger,provider);
    }
    @Test void upstreamFailureDoesNotRetry() {
        when(endpoint.get()).thenReturn(synthetic);
        when(ledger.reserve(cap)).thenReturn(new TrendlyneQuotaLedger.Reservation(true,1,1));
        when(provider.call(eq(synthetic),eq(request),any())).thenThrow(new IllegalStateException("synthetic"));
        assertEquals(TrendlynePersonalQuotaGateway.State.PROVIDER_FAILED,gateway(true,cap).execute(request).state());
        verify(ledger).reserve(cap);
        verify(provider).call(eq(synthetic),eq(request),any());
        verifyNoMoreInteractions(ledger,provider);
    }
}
