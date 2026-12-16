package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.flattrade.FlattradeOwnerSession;
import in.aitradingsystem.provider.flattrade.FlattradePiClient;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindBrokerCapitalObservationTest {
    private final UUID owner=UUID.randomUUID();
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private final ObjectMapper json=new ObjectMapper();
    private final MindBrokerPreferenceService preferences=mock(MindBrokerPreferenceService.class);
    private final FlattradeOwnerSession flat=mock(FlattradeOwnerSession.class);
    private final CustomerAngelOneSessionService angel=mock(CustomerAngelOneSessionService.class);
    private final CustomerUpstoxOAuthService upstox=mock(CustomerUpstoxOAuthService.class);
    private final MindBrokerCapitalObservation service=new MindBrokerCapitalObservation(
            preferences,flat,angel,upstox,Clock.fixed(NOW,ZoneOffset.UTC));
    @Test void flattradeCashIsReportedNotSpendableMargin() throws Exception {
        when(preferences.get(owner)).thenReturn(new MindBrokerPreferenceService.Preference("FLATTRADE",true,true,true));
        var status=mock(FlattradeOwnerSession.Status.class);
        when(status.connected()).thenReturn(true);when(flat.status(owner)).thenReturn(status);
        when(flat.read(owner,FlattradePiClient.AccountRead.FUNDS)).thenReturn(json.readTree("{\"stat\":\"Ok\",\"cash\":\"100.50\"}"));
        var r=service.observe(owner);
        assertEquals(MindBrokerCapitalObservation.Status.REPORTED,r.status());
        assertEquals("cash",r.field());
        assertEquals(new BigDecimal("100.50"),r.reportedInr());
        assertFalse(r.orderMarginVerified());assertFalse(r.orderDispatchAuthorized());
        verifyNoInteractions(angel,upstox);
    }
    @Test void staleUpstoxFundsAndNoFallback() throws Exception {
        when(preferences.get(owner)).thenReturn(new MindBrokerPreferenceService.Preference("UPSTOX",true,true,true));
        var status=mock(CustomerUpstoxOAuthService.Status.class);
        when(status.connected()).thenReturn(true);when(upstox.status(owner)).thenReturn(status);
        when(upstox.funds(owner)).thenReturn(new CustomerUpstoxOAuthService.AccountData("UPSTOX",
                NOW.minusSeconds(31),json.readTree("{\"equity\":{\"available_margin\":100}}")));
        var r=service.observe(owner);
        assertEquals(MindBrokerCapitalObservation.Status.STALE,r.status());
        assertNull(r.reportedInr());verifyNoInteractions(flat,angel);
    }
    @Test void angelZeroIsNotMissingAndFailedPayloadIsRejected() throws Exception {
        when(preferences.get(owner)).thenReturn(new MindBrokerPreferenceService.Preference("ANGEL_ONE",true,true,true));
        var status=mock(CustomerAngelOneSessionService.ConnectionStatus.class);
        when(status.connected()).thenReturn(true);when(angel.status(owner)).thenReturn(status);
        when(angel.funds(owner)).thenReturn(
            new CustomerAngelOneSessionService.BrokerRead("ANGEL_ONE",NOW,json.readTree("{\"status\":true,\"data\":{\"availablecash\":\"0\"}}")),
            new CustomerAngelOneSessionService.BrokerRead("ANGEL_ONE",NOW,json.readTree("{\"status\":false,\"data\":{\"availablecash\":\"100\"}}")));
        assertEquals(BigDecimal.ZERO,service.observe(owner).reportedInr());
        assertEquals(MindBrokerCapitalObservation.Status.UNAVAILABLE,service.observe(owner).status());
        verifyNoInteractions(flat,upstox);
    }
}
