package in.aitradingsystem.tradingrooms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MindSwingPaperServiceTest {
    @Test void noOwnerMeansNoAutomaticRoomOrOrders() {
        var calendar=mock(MarketSessionCalendar.class);
        var service=new MindSwingPaperService(null,null,null,null,calendar,Clock.systemUTC(),"");
        assertThat(service.rooms()).isEmpty();
        verifyNoInteractions(calendar);
    }

    @Test void mondayAcceptsFridaysCompletedDailyBarButRejectsThursdays() {
        var calendar=mock(MarketSessionCalendar.class);
        var zone=ZoneId.of("Asia/Kolkata");
        var monday=LocalDate.of(2026,12,21);
        for(int i=0;i<4;i++) {
            var day=monday.minusDays(i);
            when(calendar.session(day)).thenReturn(new MarketSession(day,
                day.atTime(9,15).atZone(zone),day.atTime(15,30).atZone(zone),i==3));
        }
        var service=new MindSwingPaperService(null,null,null,null,calendar,Clock.systemUTC(),"");
        Instant now=monday.atTime(10,0).atZone(zone).toInstant();
        assertThat(service.latestCompletedBar(monday.minusDays(3).atStartOfDay(zone).toInstant(),now)).isTrue();
        assertThat(service.latestCompletedBar(monday.minusDays(4).atStartOfDay(zone).toInstant(),now)).isFalse();
    }

    @Test void positionalAndSwingHoldWindowsRemainDistinct() {
        var entry=Instant.parse("2026-12-18T04:30:00Z");
        assertThat(MindSwingPaperService.exitDueAt("EQUITY_SWING",entry))
            .isEqualTo(entry.plusSeconds(15L*86400));
        assertThat(MindSwingPaperService.exitDueAt("EQUITY_POSITIONAL",entry))
            .isEqualTo(entry.plusSeconds(45L*86400));
        assertThat(MindSwingPaperService.exitDueAt("EQUITY_MULTIBAGGER",entry))
            .isEqualTo(entry.plusSeconds(365L*86400));
    }

    @Test void longTermPaperHypothesisRequiresBreakoutAndAnActualDoubleTarget() {
        assertThat(MindSwingPaperService.eligibleResearchKind("EQUITY_MULTIBAGGER",
            "SWING_52W_HIGH_BREAKOUT_V1")).isTrue();
        assertThat(MindSwingPaperService.eligibleResearchKind("EQUITY_MULTIBAGGER",
            "SWING_RSI_V1")).isFalse();
        assertThat(MindSwingPaperService.targetFor("EQUITY_MULTIBAGGER",
            new BigDecimal("100.00"),new BigDecimal("120.00")))
            .isEqualByComparingTo("200.00");
    }
}
