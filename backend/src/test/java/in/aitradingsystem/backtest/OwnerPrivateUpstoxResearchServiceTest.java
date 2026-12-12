package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OwnerPrivateUpstoxResearchServiceTest {
    @Test void rejectsOtherSubjectsBeforeAnyDatabaseOrInstrumentRead(){
        var jdbc=mock(JdbcTemplate.class);
        var instruments=mock(InstrumentMasterService.class);
        var calendar=mock(MarketSessionCalendar.class);
        var identities=mock(UpstoxNseEquityIsinSource.class);
        var replay=mock(IntradayResearchBatchBacktestService.class);
        var service=new OwnerPrivateUpstoxResearchService(jdbc,instruments,calendar,identities,replay,
                Clock.systemUTC(),"bound-owner");
        assertThatThrownBy(()->service.run("different-owner",null)).isInstanceOf(SecurityException.class);
        assertThat(service.authorizes(null)).isFalse();
        verifyNoInteractions(jdbc,instruments,calendar,identities,replay);
    }
    @Test void rejectsInvalidWindowWithoutDatabaseRead(){
        var jdbc=mock(JdbcTemplate.class);
        var instruments=mock(InstrumentMasterService.class);
        var service=new OwnerPrivateUpstoxResearchService(jdbc,instruments,mock(MarketSessionCalendar.class),
                mock(UpstoxNseEquityIsinSource.class),mock(IntradayResearchBatchBacktestService.class),
                Clock.systemUTC(),"bound-owner");
        assertThat(service.run("bound-owner",null).status())
                .isEqualTo(IntradayResearchBatchBacktestService.Status.INCOMPLETE_DATA);
        verifyNoInteractions(jdbc,instruments);
    }
}
