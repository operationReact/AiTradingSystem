package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.flattrade.FlattradeOwnerSession;
import in.aitradingsystem.provider.flattrade.FlattradePiClient;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MindBrokerPreferenceServiceTest {
    @Test void defaultIsFlattradeAndDisabledSelectionIsRejected() {
        var p=MindBrokerPreferenceService.DEFAULT;
        assertEquals("FLATTRADE",p.defaultBroker());
        assertTrue(p.valid());
        assertFalse(p.angelOneEnabled());
        assertFalse(p.upstoxEnabled());
        assertFalse(new MindBrokerPreferenceService.Preference("FLATTRADE",false,true,true).valid());
        assertTrue(new MindBrokerPreferenceService.Preference("NONE",false,false,false).valid());
        assertFalse(new MindBrokerPreferenceService.Preference("UPSTOX",true,false,null).valid());
    }

    @Test void disconnectedDefaultNeverFallsBackToAnotherBroker() {
        var flat=mock(FlattradeOwnerSession.class);
        var angel=mock(CustomerAngelOneSessionService.class);
        var upstox=mock(CustomerUpstoxOAuthService.class);
        var service=new MindBrokerPreferenceService(mock(JdbcClient.class),flat,angel,upstox) {
            @Override public Preference get(UUID owner) { return DEFAULT; }
        };
        UUID owner=UUID.randomUUID();
        when(flat.status(owner)).thenReturn(new FlattradeOwnerSession.Status(true,false,null,false));
        var context=service.context(owner);
        assertEquals("FLATTRADE",context.broker());
        assertEquals("NOT_CONNECTED",context.status());
        assertNull(context.holdingsCount());
        assertFalse(context.executionAuthorized());
        verifyNoInteractions(angel,upstox);
    }

    @Test void connectedFlattradeReadsOnlySelectedOwnersHoldings() throws Exception {
        var flat=mock(FlattradeOwnerSession.class);
        var angel=mock(CustomerAngelOneSessionService.class);
        var upstox=mock(CustomerUpstoxOAuthService.class);
        var service=new MindBrokerPreferenceService(mock(JdbcClient.class),flat,angel,upstox) {
            @Override public Preference get(UUID owner) { return DEFAULT; }
        };
        UUID owner=UUID.randomUUID();
        when(flat.status(owner)).thenReturn(new FlattradeOwnerSession.Status(true,true,null,false));
        when(flat.read(owner,FlattradePiClient.AccountRead.HOLDINGS)).thenReturn(
            new ObjectMapper().readTree("[{\"holdqty\":3}]"));
        var context=service.context(owner);
        assertEquals("READ_VERIFIED",context.status());
        assertEquals("FLATTRADE",context.broker());
        assertEquals(1,context.holdingsCount());
        assertFalse(context.executionAuthorized());
        verify(flat).read(owner,FlattradePiClient.AccountRead.HOLDINGS);
        verifyNoInteractions(angel,upstox);
    }

    @Test void unknownHoldingsAreNotZero() throws Exception {
        var mapper=new ObjectMapper();
        assertEquals(0,MindBrokerPreferenceService.holdingsCount(mapper.readTree("[]")));
        assertNull(MindBrokerPreferenceService.holdingsCount(mapper.readTree("{\"status\":false,\"data\":[]}")));
        assertNull(MindBrokerPreferenceService.holdingsCount(mapper.readTree("[{\"emsg\":\"failed\"}]")));
        assertEquals(1,MindBrokerPreferenceService.holdingsCount(mapper.readTree("[{\"holdqty\":3}]")));
    }
}
