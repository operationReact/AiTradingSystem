package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import in.aitradingsystem.provider.angelone.CustomerAngelOneLiveQuoteService.LiveQuote;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OwnerMarketQuoteStreamPilotTest {
    private static final Instant NOW=Instant.parse("2026-12-16T04:00:00Z");
    private static final String ISSUER="https://example.invalid";
    private final AppAngelOneMarketFeedService feed=mock(AppAngelOneMarketFeedService.class);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final CustomerIdentityStore identities=mock(CustomerIdentityStore.class);
    private final GoldenSourceRightsRepository rights=mock(GoldenSourceRightsRepository.class);
    private JwtAuthenticationToken auth(String subject,Instant expiry){
        var jwt=Jwt.withTokenValue("fixture").header("alg","RS256").issuer(ISSUER)
                .subject(subject).issuedAt(NOW.minusSeconds(60)).expiresAt(expiry).build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
    }
    private OwnerMarketQuoteStreamPilot pilot(){
        return new OwnerMarketQuoteStreamPilot(feed,instruments,identities,rights,Clock.fixed(NOW,ZoneOffset.UTC),"owner");
    }
    private void allow(){
        when(identities.find("cognito",ISSUER,"owner")).thenReturn(Optional.of(
                new CustomerIdentityStore.CustomerAccount(UUID.randomUUID(),"ACTIVE","CUSTOMER","Owner","owner@example.invalid")));
        when(rights.isPermitted("ANGEL_ONE","live_equity",GoldenSourceRightsRepository.Use.END_USER_DISPLAY,NOW)).thenReturn(true);
    }
    @Test void deniesNonOwnerExpiredAndMissingDisplayReceiptBeforeAccessingFeed(){
        try(var pilot=pilot()){
            assertEquals(403,assertThrows(ResponseStatusException.class,()->pilot.stream(auth("other",NOW.plusSeconds(60)),List.of(1L))).getStatusCode().value());
            assertEquals(403,assertThrows(ResponseStatusException.class,()->pilot.stream(auth("owner",NOW.minusSeconds(1)),List.of(1L))).getStatusCode().value());
            when(identities.find("cognito",ISSUER,"owner")).thenReturn(Optional.of(
                    new CustomerIdentityStore.CustomerAccount(UUID.randomUUID(),"ACTIVE","CUSTOMER","Owner","owner@example.invalid")));
            assertEquals(403,assertThrows(ResponseStatusException.class,()->pilot.stream(auth("owner",NOW.plusSeconds(60)),List.of(1L))).getStatusCode().value());
            verifyNoInteractions(feed,instruments);
        }
    }
    @Test void rosterBoundAndSingleSubscriberAreEnforced(){
        allow();
        var auth=auth("owner",NOW.plusSeconds(60));
        var instrument=new Instrument(1L,"NSE_CM","NSE","123","TEST-EQ","Test","EQ",null,null,1,new BigDecimal(".05"),UUID.randomUUID());
        when(instruments.activeInstrumentsByIds(List.of(1L))).thenReturn(java.util.Map.of(1L,instrument));
        when(feed.cachedSnapshot(List.of(instrument))).thenReturn(List.of(
                new LiveQuote(1L,"NSE","TEST-EQ",null,null,null,"UNAVAILABLE",null)));
        try(var pilot=pilot()){
            assertEquals(400,assertThrows(ResponseStatusException.class,()->pilot.stream(auth,List.of(1L,1L))).getStatusCode().value());
            assertEquals(400,assertThrows(ResponseStatusException.class,()->pilot.stream(auth,java.util.stream.LongStream.rangeClosed(1,31).boxed().toList())).getStatusCode().value());
            assertEquals(200,pilot.stream(auth,List.of(1L)).getStatusCode().value());
            assertEquals(409,assertThrows(ResponseStatusException.class,()->pilot.stream(auth,List.of(1L))).getStatusCode().value());
            verify(feed,timeout(2500).atLeastOnce()).cachedSnapshot(List.of(instrument));
            verify(feed,never()).snapshot(any());
        }
    }
    @Test void coalescesIdenticalRowsButPublishesPriceTimestampAndStatusChanges(){
        var first=new LiveQuote(1L,"NSE","TEST-EQ",new BigDecimal("100"),NOW,NOW,"LIVE","ANGEL_ONE_SMARTAPI_WS_V2");
        var next=new LiveQuote(1L,"NSE","TEST-EQ",new BigDecimal("100"),NOW.plusSeconds(1),NOW.plusSeconds(1),"LIVE","ANGEL_ONE_SMARTAPI_WS_V2");
        var down=new LiveQuote(1L,"NSE","TEST-EQ",null,null,null,"RECONNECTING",null);
        assertTrue(OwnerMarketQuoteStreamPilot.shouldSend(null,List.of(first),null,NOW));
        assertFalse(OwnerMarketQuoteStreamPilot.shouldSend(List.of(first),List.of(first),NOW,NOW.plusSeconds(4)));
        assertTrue(OwnerMarketQuoteStreamPilot.shouldSend(List.of(first),List.of(first),NOW,NOW.plusSeconds(5)));
        assertTrue(OwnerMarketQuoteStreamPilot.shouldSend(List.of(first),List.of(next),NOW,NOW.plusSeconds(1)));
        assertTrue(OwnerMarketQuoteStreamPilot.shouldSend(List.of(first),List.of(down),NOW,NOW.plusSeconds(1)));
    }
}
