package in.aitradingsystem.marketdata;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static in.aitradingsystem.marketdata.BrokerCapabilityRegistry.Broker.*;
import static in.aitradingsystem.marketdata.BrokerCapabilityRegistry.Capability.*;

class MindMarketDataGatewayTest {
    private static final Instant NOW=Instant.parse("2026-12-14T04:00:00Z");
    private static final Clock CLOCK=Clock.fixed(NOW,ZoneOffset.UTC);
    private static MindEquityDataSource adapter(BrokerCapabilityRegistry.Broker broker){
        var a=mock(MindEquityDataSource.class);when(a.broker()).thenReturn(broker);
        when(a.enabled()).thenReturn(true);when(a.minuteBatchLimit()).thenReturn(500);return a;
    }
    @Test void standardizedDefaultsAndNoAccountFailover(){
        var r=new BrokerCapabilityRegistry(new MockEnvironment());
        assertEquals(UPSTOX,r.route(LIVE_EQUITY).primary());
        assertEquals(ANGEL_ONE,r.route(LIVE_EQUITY).fallback());
        assertEquals(FLATTRADE,r.route(ORDER_EXECUTION).primary());
        assertNull(r.route(ORDER_EXECUTION).fallback());
        assertThrows(IllegalArgumentException.class,()->new BrokerCapabilityRegistry(new MockEnvironment()
            .withProperty("MINTTICK_CAPABILITY_ORDER_EXECUTION_FALLBACK","UPSTOX")));
    }
    @Test void unavailableOrUnauthorizedFallbackIsNeverInvented(){
        var rights=mock(GoldenSourceRightsRepository.class);
        var up=adapter(UPSTOX);
        var g=new MindMarketDataGateway(new BrokerCapabilityRegistry(new MockEnvironment()),rights,CLOCK,List.of(up));
        assertEquals(up,g.preflightSource());
        assertThrows(IllegalStateException.class,g::select);
        verify(up,never()).currentRoster();
        var angel=adapter(ANGEL_ONE);
        when(rights.isPermitted("ANGEL_ONE","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(true);
        var withFallback=new MindMarketDataGateway(new BrokerCapabilityRegistry(new MockEnvironment()),rights,CLOCK,List.of(up,angel));
        assertEquals(angel,withFallback.select());
        when(rights.isPermitted("UPSTOX","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(true);
        assertEquals(up,withFallback.select());
    }
    @Test void policyReadinessDistinguishesMissingDisabledDeniedAndFallback(){
        var rights=mock(GoldenSourceRightsRepository.class);
        var up=adapter(UPSTOX);
        var angel=adapter(ANGEL_ONE);
        var registry=new BrokerCapabilityRegistry(new MockEnvironment());
        var missing=new MindMarketDataGateway(registry,rights,CLOCK,List.of(up));
        var first=missing.readiness();
        assertEquals(MindMarketDataGateway.ReadinessState.INFERENCE_NOT_PERMITTED,first.sources().getFirst().state());
        assertEquals(MindMarketDataGateway.ReadinessState.ADAPTER_MISSING,first.sources().getLast().state());
        assertNull(first.preferredPolicyReadySource());
        when(up.enabled()).thenReturn(false);
        when(rights.isPermitted("ANGEL_ONE","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(true);
        var both=new MindMarketDataGateway(registry,rights,CLOCK,List.of(up,angel));
        var fallback=both.readiness();
        assertEquals(MindMarketDataGateway.ReadinessState.SOURCE_DISABLED,fallback.sources().getFirst().state());
        assertEquals(MindMarketDataGateway.ReadinessState.POLICY_READY,fallback.sources().getLast().state());
        assertEquals("ANGEL_ONE",fallback.preferredPolicyReadySource());
        when(up.enabled()).thenReturn(true);
        when(rights.isPermitted("UPSTOX","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW))
            .thenThrow(new IllegalStateException("database unavailable"));
        assertEquals(MindMarketDataGateway.ReadinessState.RIGHTS_UNAVAILABLE,both.readiness().sources().getFirst().state());
        verify(up,never()).currentRoster();
        verify(angel,never()).currentRoster();
    }
    @Test void capabilityRoutesMustAgreeForSessionAndReadsMustRemainAuthorized(){
        var rights=mock(GoldenSourceRightsRepository.class);
        var up=adapter(UPSTOX);
        when(rights.isPermitted("UPSTOX","live_equity",GoldenSourceRightsRepository.Use.MODEL_INFERENCE,NOW)).thenReturn(true,false);
        var g=new MindMarketDataGateway(new BrokerCapabilityRegistry(new MockEnvironment()),rights,CLOCK,List.of(up));
        assertThrows(IllegalStateException.class,()->g.previous(up,List.of("key"),NOW.minusSeconds(60)));
        verify(up,never()).previousMinutes(anyList(),any());
        var r=new BrokerCapabilityRegistry(new MockEnvironment()
            .withProperty("MINTTICK_CAPABILITY_SESSION_RECOVERY_PRIMARY","ANGEL_ONE")
            .withProperty("MINTTICK_CAPABILITY_SESSION_RECOVERY_FALLBACK","NONE"));
        assertThrows(IllegalStateException.class,()->new MindMarketDataGateway(r,rights,CLOCK,List.of(up)).select());
    }
}
