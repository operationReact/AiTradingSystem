package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MindScheduledReadinessTest {
    @Test void onlyCompletedSlotsMayEnterIntradayPreflight() {
        var calendar=mock(MarketSessionCalendar.class);
        var interval=HistoricalCandleInterval.FIVE_MINUTE;
        var first=Instant.parse("2026-12-02T03:45:00Z");
        var next=first.plusSeconds(300);
        when(calendar.expectedSlots(LocalDate.of(2026,12,2),interval)).thenReturn(List.of(
            new ExpectedCandleSlot(first,interval),new ExpectedCandleSlot(next,interval)));
        var scheduler=new MindTieredResearchScheduler(mock(ResearchScanRepository.class),
            mock(ResearchScanService.class),mock(DailySwingScanService.class),calendar,
            Clock.fixed(next,ZoneOffset.UTC),true);
        assertThat(scheduler.completedIntradaySlot(first,interval,Duration.ofMinutes(5))).isNull();
        assertThat(scheduler.completedIntradaySlot(next,interval,Duration.ofMinutes(5))).isEqualTo(first);
        assertThat(scheduler.completedIntradaySlot(next.plusSeconds(300),interval,Duration.ofMinutes(5))).isEqualTo(next);
    }
    @Test void noCompletedSlotsOrEmptySelectionRequiresNoDatabaseQuery() {
        var jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var repo=new ResearchScanRepository(jdbc);
        assertThat(repo.scheduledReadyStocks(List.of(),"FIVE_MINUTE",64,null,Instant.EPOCH)).isEmpty();
        verifyNoInteractions(jdbc);
    }
}
