package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.instrument.Instrument;
import java.time.ZoneId;
import java.math.BigDecimal;
import java.util.UUID;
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
    @Test void dailyOnlyPremarketRecordsAllRosterCoverageAndDoesNotPollIntraday() {
        var repo=mock(ResearchScanRepository.class);
        var intraday=mock(ResearchScanService.class);
        var swing=mock(DailySwingScanService.class);
        var calendar=mock(MarketSessionCalendar.class);
        var now=Instant.parse("2026-12-18T03:15:00Z");
        var zone=ZoneId.of("Asia/Kolkata");
        var day=now.atZone(zone).toLocalDate();
        var previous=Instant.parse("2026-12-17T03:45:00Z");
        when(calendar.session(day)).thenReturn(new MarketSession(day,day.atTime(9,15).atZone(zone),
            day.atTime(15,30).atZone(zone),true));
        var instrument=new Instrument(1L,"NSE_CM","NSE","1","TEST-EQ","Test","EQ",null,
            null,1,BigDecimal.ONE,UUID.randomUUID());
        when(repo.mindUniverseEnforced()).thenReturn(true);
        when(repo.mindStockLimit()).thenReturn(1500);
        when(repo.mindRoster()).thenReturn(List.of(new MindRosterPolicy.Stock(instrument,1,BigDecimal.ONE)));
        var shortWarmup=mock(ScannerStrategy.class);
        var longWarmup=mock(ScannerStrategy.class);
        when(shortWarmup.minimumCandles()).thenReturn(20);
        when(longWarmup.minimumCandles()).thenReturn(201);
        when(swing.swingStrategies()).thenReturn(List.of(shortWarmup,longWarmup));
        when(swing.mostRecentCompletedDailySlot(now)).thenReturn(previous);
        when(repo.scheduledReadyStocks(List.of(instrument),"ONE_DAY",20,previous,now))
            .thenReturn(List.of(instrument));
        when(swing.runIndependentDaily(1,List.of(instrument))).thenReturn(mock(ResearchScanSummary.class));
        var scheduler=new MindTieredResearchScheduler(repo,intraday,swing,calendar,
            Clock.fixed(now,ZoneOffset.UTC),false,true);
        scheduler.priority();
        scheduler.active();
        scheduler.daily();
        scheduler.premarketSwing();
        verify(repo,never()).scheduledReadyStocks(anyList(),anyString(),anyInt(),any(),any());
        verify(swing).runIndependentDaily(1,List.of(instrument));
        verifyNoInteractions(intraday);
    }
    @Test void premarketDoesNotRunOnHolidayOrWhenDisabled() {
        var repo=mock(ResearchScanRepository.class);
        var swing=mock(DailySwingScanService.class);
        var calendar=mock(MarketSessionCalendar.class);
        var now=Instant.parse("2026-12-18T03:15:00Z");
        var day=LocalDate.of(2026,12,18);
        when(repo.mindUniverseEnforced()).thenReturn(true);
        when(calendar.session(day)).thenReturn(new MarketSession(day,null,null,false));
        new MindTieredResearchScheduler(repo,mock(ResearchScanService.class),swing,calendar,
            Clock.fixed(now,ZoneOffset.UTC),false,true).premarketSwing();
        new MindTieredResearchScheduler(repo,mock(ResearchScanService.class),swing,calendar,
            Clock.fixed(now,ZoneOffset.UTC),false,false).premarketSwing();
        verifyNoInteractions(swing);
    }
    @Test void premarketRunsWhenTieredAndSwingResearchAreBothEnabled() {
        var repo=mock(ResearchScanRepository.class);
        var swing=mock(DailySwingScanService.class);
        var calendar=mock(MarketSessionCalendar.class);
        var now=Instant.parse("2026-12-18T03:15:00Z");
        var day=LocalDate.of(2026,12,18);
        var zone=ZoneId.of("Asia/Kolkata");
        when(repo.mindUniverseEnforced()).thenReturn(true);
        when(calendar.session(day)).thenReturn(new MarketSession(day,day.atTime(9,15).atZone(zone),
            day.atTime(15,30).atZone(zone),true));
        when(repo.mindStockLimit()).thenReturn(1500);
        when(repo.mindRoster()).thenReturn(List.of());
        new MindTieredResearchScheduler(repo,mock(ResearchScanService.class),swing,calendar,
            Clock.fixed(now,ZoneOffset.UTC),true,true).premarketSwing();
        verify(repo).mindRoster();
    }
}
