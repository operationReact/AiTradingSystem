package in.aitradingsystem.marketdata;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarketDataQualityServiceTest {
    private final MarketSessionCalendar calendar = mock(MarketSessionCalendar.class);
    private final MarketDataQualityRepository repository = mock(MarketDataQualityRepository.class);
    private final MarketDataQualityService service = new MarketDataQualityService(
            calendar, repository, new CandleGapDetector(), new ObjectMapper().findAndRegisterModules(), 0.0);
    private static final Instant START = Instant.parse("2026-10-29T03:45:00Z");
    private static final HistoricalCandleInterval INTERVAL = HistoricalCandleInterval.ONE_MINUTE;

    @Test
    void evaluatesAndPersistsMissingCandle() {
        when(calendar.expectedSlots(LocalDate.of(2026, 10, 29), INTERVAL))
                .thenReturn(List.of(new ExpectedCandleSlot(START, INTERVAL)));
        var result = service.evaluate(10, INTERVAL, START, START.plusSeconds(60));
        assertEquals("INCOMPLETE", result.status());
        assertEquals(1, result.missingCandles());
        verify(repository).upsertQualityResult(eq(result), anyString());
        assertFalse(service.eligibleForResearch(result));
    }

    @Test
    void failsClosedWhenNoQualitySnapshotExists() {
        assertFalse(service.eligibleForResearch(10, INTERVAL));
        when(repository.findLatest(10, INTERVAL)).thenReturn("HEALTHY");
        assertTrue(service.eligibleForResearch(10, INTERVAL));
    }

    @Test
    void rejectsUnboundedAndInvalidWindows() {
        assertThrows(IllegalArgumentException.class, () -> service.evaluate(1, INTERVAL,
                START, START.plusSeconds(371L * 86400)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluate(0, INTERVAL,
                START, START.plusSeconds(60)));
    }

    @Test
    void dailyWindowCoversTwoHundredFiftyThreeSessionWarmupButStaysBounded() {
        var daily = HistoricalCandleInterval.ONE_DAY;
        // Real PAPER case: 253 Angel One daily bars from 2025-12-10 IST to 2026-12-17 IST = 373 days.
        Instant first = Instant.parse("2025-12-09T18:30:00Z");
        Instant end = Instant.parse("2026-12-17T18:30:00Z");
        when(calendar.expectedSlots(any(LocalDate.class), eq(daily))).thenReturn(List.of());
        assertDoesNotThrow(() -> service.evaluate(10, daily, first, end));
        assertThrows(IllegalArgumentException.class, () -> service.evaluate(10, daily,
                first, first.plusSeconds(401L * 86400)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluate(10, INTERVAL,
                first, end));
    }

    @Test
    void recognizesProviderMidnightDailyBarsAsTheSameCompletedExchangeSessions() {
        var daily = HistoricalCandleInterval.ONE_DAY;
        Instant first = Instant.parse("2026-10-28T18:30:00Z"); // 29 Oct 00:00 IST
        Instant second = first.plusSeconds(86400);
        when(calendar.expectedSlots(LocalDate.of(2026, 10, 29), daily))
                .thenReturn(List.of(new ExpectedCandleSlot(Instant.parse("2026-10-29T03:45:00Z"), daily)));
        when(calendar.expectedSlots(LocalDate.of(2026, 10, 30), daily))
                .thenReturn(List.of(new ExpectedCandleSlot(Instant.parse("2026-10-30T03:45:00Z"), daily)));
        when(repository.candleTimes(10, daily, first, second.plusSeconds(86400)))
                .thenReturn(List.of(first, second));

        var result = service.evaluate(10, daily, first, second.plusSeconds(86400));
        assertEquals("HEALTHY", result.status());
        assertEquals(2, result.expectedCandles());
        assertEquals(0, result.missingCandles());
        verify(repository).upsertQualityResult(eq(result), anyString());
    }
}
