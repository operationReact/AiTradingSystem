package in.aitradingsystem.mind;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class MindOwnerBrokerGuardTest {
    @Test void flattradeDefaultCannotFallBackToUpstoxOrAngel() {
        for (String broker : java.util.List.of("UPSTOX","ANGEL_ONE","FLATTRADE")) {
            var ex=assertThrows(ResponseStatusException.class,()->MindOwnerBrokerGuard.requireCompatible(
                MindBrokerPreferenceService.DEFAULT,broker));
            assertEquals("MIND_FLATTRADE_ORDER_ADAPTER_UNAVAILABLE",ex.getReason());
        }
    }
    @Test void selectedExistingAdapterOnlyAndNoDisabledAccount() {
        var upstox=new MindBrokerPreferenceService.Preference("UPSTOX",true,true,true);
        assertDoesNotThrow(()->MindOwnerBrokerGuard.requireCompatible(upstox,"UPSTOX"));
        assertThrows(ResponseStatusException.class,()->MindOwnerBrokerGuard.requireCompatible(upstox,"ANGEL_ONE"));
        assertThrows(ResponseStatusException.class,()->MindOwnerBrokerGuard.requireCompatible(
            new MindBrokerPreferenceService.Preference("NONE",false,false,false),"UPSTOX"));
    }
}
