package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class MindRoomProvisionerTest {
    @Test void coversEveryRequestedRoomTypeOnce() {
        assertThat(MindRoomProvisioner.SPECS).extracting(MindRoomProvisioner.Spec::kind)
            .containsExactlyInAnyOrder("EQUITY_INTRADAY","EQUITY_SWING","EQUITY_POSITIONAL",
                "EQUITY_MULTIBAGGER","OPTIONS_INTRADAY","OPTIONS_POSITIONAL",
                "FUTURES_INTRADAY","FUTURES_POSITIONAL");
    }
    @Test void invalidOwnerNeverCreatesRooms() {
        var jdbc=mock(JdbcClient.class);
        new MindRoomProvisioner(jdbc,mock(CustomerPaperWalletService.class),
            mock(org.springframework.beans.factory.ObjectProvider.class),"").ensure();
        verifyNoInteractions(jdbc);
    }
}
