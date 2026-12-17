package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class MindAutoPaperRoomProvisionerTest {
    @Test
    void provisionsOneIntradayAndOnePositionalFnoPaperRoom() {
        assertThat(MindAutoPaperRoomProvisioner.ROOMS)
            .extracting(MindAutoPaperRoomProvisioner.Spec::focus)
            .containsExactly("INTRADAY","SWING");
        assertThat(MindAutoPaperRoomProvisioner.BUDGET_INR).isBetween(1000L,10_000_000L);
    }

    @Test
    void invalidOwnerConfigurationDoesNothing() {
        JdbcClient jdbc=mock(JdbcClient.class);
        new MindAutoPaperRoomProvisioner(jdbc,null,null,"").ensure();
        verifyNoInteractions(jdbc);
    }
}
