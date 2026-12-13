package in.aitradingsystem.mind;

import in.aitradingsystem.execution.OrderExecutionMode;
import in.aitradingsystem.execution.TradingExecutionAuthority;
import in.aitradingsystem.marketdata.BrokerCapabilityRegistry.Broker;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindExecutionRoutePlannerTest {
    private static final Instant NOW=Instant.parse("2026-12-14T04:00:00Z");
    @Test void paperDestinationIsIndependentOfBrokerAndNeverDispatches(){
        var a=new TradingExecutionAuthority.Snapshot("PAPER",OrderExecutionMode.MANUAL);
        for(var b:Broker.values()){
            var p=new MindBrokerPreferenceService.Preference(b.name(),true,true,true);
            var c=MindExecutionRoutePlanner.configuration(p,a,Broker.FLATTRADE,2,NOW);
            assertEquals(b.name(),c.selectedBroker());
            assertEquals("FLATTRADE",c.platformDefault());
            assertEquals("PAPER_SIMULATOR",c.destination());
            assertEquals(2,c.fundedIntradayPaperRooms());
            assertFalse(c.automaticBrokerFallback());
            assertFalse(c.orderDispatchAuthorized());
        }
    }
    @Test void disabledSelectionNeverFallsBackEvenWhenOtherBrokersAreEnabled(){
        var p=new MindBrokerPreferenceService.Preference("NONE",true,true,true);
        var c=MindExecutionRoutePlanner.configuration(p,
            new TradingExecutionAuthority.Snapshot("PAPER",OrderExecutionMode.AUTOMATED),Broker.FLATTRADE,1,NOW);
        assertEquals("NONE",c.selectedBroker());
        assertEquals("DISABLED",c.destination());
        assertFalse(c.orderDispatchAuthorized());
    }
    @Test void liveModeIsNeverTranslatedIntoBrokerDispatch(){
        var p=new MindBrokerPreferenceService.Preference("FLATTRADE",true,false,false);
        var c=MindExecutionRoutePlanner.configuration(p,
            new TradingExecutionAuthority.Snapshot("LIVE",OrderExecutionMode.AUTOMATED),Broker.FLATTRADE,1,NOW);
        assertEquals("LIVE_UNAVAILABLE",c.destination());
        assertFalse(c.orderDispatchAuthorized());
    }
}
