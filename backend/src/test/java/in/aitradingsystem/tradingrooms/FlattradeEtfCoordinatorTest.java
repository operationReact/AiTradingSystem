package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.flattrade.FlattradeOwnerSession;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlattradeEtfCoordinatorTest {
    private final UUID owner = UUID.randomUUID(), room = UUID.randomUUID(), id = UUID.randomUUID();
    private final String tag = "MTabcdefgh12";
    private final BigDecimal price = new BigDecimal("100.00");
    private final CustomerLiveEquityOrderService orders = mock(CustomerLiveEquityOrderService.class);
    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final FlattradeOwnerSession flattrade = mock(FlattradeOwnerSession.class);
    private final CustomerAngelOneSessionService angel = mock(CustomerAngelOneSessionService.class);
    private final CustomerUpstoxOAuthService upstox = mock(CustomerUpstoxOAuthService.class);

    private LiveEquityOrderCoordinator coordinator(boolean enabled, boolean master) {
        return new LiveEquityOrderCoordinator(orders, mock(CustomerExecutionReadinessService.class),
            instruments, angel, upstox, new LiveEquityExecutionPolicy(master), flattrade, enabled);
    }
    private CustomerLiveEquityOrderService.Order order(String state) {
        return new CustomerLiveEquityOrderService.Order(id, room, "FLATTRADE", 42L,
            "TESTETF-EQ", "NSE", "BUY", 2, price, state, null, 0,
            "FLATTRADE_DELIVERY_ORDER_CLAIMED", Instant.now(), Instant.now());
    }
    private CustomerLiveEquityOrderService.Claim claim(boolean fresh) {
        return new CustomerLiveEquityOrderService.Claim(order("SUBMITTING"), fresh, tag);
    }
    private void verifiedInstrument(String type) {
        when(instruments.requireActiveInstrument(42L)).thenReturn(new Instrument(42L,
            "NSE_CM", "NSE", "123", "TESTETF-EQ", "Synthetic ETF", type,
            null, null, 1, new BigDecimal("0.05"), UUID.randomUUID()));
    }
    private LiveEquityOrderCoordinator.Dispatch dispatch(LiveEquityOrderCoordinator c) {
        return c.dispatchClaimedFlattradeEtfDelivery(owner, room, claim(true),
            LiveEquityOrderCoordinator.ETF_DELIVERY_CONSENT);
    }

    @Test void gatesAndWrongConsentRefuseBeforeClaimConsumption() {
        assertThrows(ResponseStatusException.class, () -> dispatch(coordinator(false, true)));
        assertThrows(ResponseStatusException.class, () -> dispatch(coordinator(true, false)));
        assertThrows(ResponseStatusException.class, () -> coordinator(true,true)
            .dispatchClaimedFlattradeEtfDelivery(owner, room, claim(true), LiveEquityOrderCoordinator.CONSENT));
        verifyNoInteractions(orders, flattrade, angel, upstox);
    }

    @Test void dispatchConsumesDurableClaimBeforeBrokerAndWritesAcknowledgement() {
        when(orders.beginFlattradeDeliveryDispatch(owner, room, id, tag))
            .thenReturn(Optional.of(order("SUBMITTING")), Optional.empty());
        verifiedInstrument("ETF");
        when(flattrade.submitClaimedEtfDeliveryOnce(owner, "NSE", "TESTETF-EQ", 2, price, tag))
            .thenReturn(new FlattradeOwnerSession.DeliverySubmission("ACKNOWLEDGED","1234","FLATTRADE_ACKNOWLEDGED"));
        when(orders.recordDispatchOutcome(owner, room, id, LiveEquityOrderState.ACKNOWLEDGED,
            "1234", "FLATTRADE_ACKNOWLEDGED")).thenReturn(order("ACKNOWLEDGED"));
        assertEquals("ACKNOWLEDGED", dispatch(coordinator(true,true)).order().state());
        var sequence = inOrder(orders, flattrade);
        sequence.verify(orders).beginFlattradeDeliveryDispatch(owner, room, id, tag);
        sequence.verify(flattrade).submitClaimedEtfDeliveryOnce(owner,"NSE","TESTETF-EQ",2,price,tag);
        sequence.verify(orders).recordDispatchOutcome(owner,room,id,LiveEquityOrderState.ACKNOWLEDGED,
            "1234","FLATTRADE_ACKNOWLEDGED");
        assertThrows(ResponseStatusException.class, () -> dispatch(coordinator(true,true)));
        verify(flattrade, times(1)).submitClaimedEtfDeliveryOnce(owner,"NSE","TESTETF-EQ",2,price,tag);
        verifyNoInteractions(angel, upstox);
    }

    @Test void nonEtfInstrumentNeverReachesBroker() {
        when(orders.beginFlattradeDeliveryDispatch(owner,room,id,tag))
            .thenReturn(Optional.of(order("SUBMITTING")));
        verifiedInstrument("EQ");
        when(orders.recordDispatchOutcome(owner,room,id,LiveEquityOrderState.REJECTED,null,
            "FLATTRADE_ETF_INSTRUMENT_NOT_VERIFIED")).thenReturn(order("REJECTED"));
        assertEquals("REJECTED", dispatch(coordinator(true,true)).order().state());
        verifyNoInteractions(flattrade, angel, upstox);
    }

    @Test void ambiguousFailureStaysUnknownAndIsNotRetried() {
        when(orders.beginFlattradeDeliveryDispatch(owner,room,id,tag))
            .thenReturn(Optional.of(order("SUBMITTING")));
        verifiedInstrument("ETF");
        when(flattrade.submitClaimedEtfDeliveryOnce(owner,"NSE","TESTETF-EQ",2,price,tag))
            .thenThrow(new IllegalStateException("synthetic failure"));
        when(orders.recordDispatchOutcome(owner,room,id,LiveEquityOrderState.UNKNOWN,null,
            "FLATTRADE_DISPATCH_UNCERTAIN")).thenReturn(order("UNKNOWN"));
        assertEquals("UNKNOWN", dispatch(coordinator(true,true)).order().state());
        verify(flattrade,times(1)).submitClaimedEtfDeliveryOnce(owner,"NSE","TESTETF-EQ",2,price,tag);
    }
}
