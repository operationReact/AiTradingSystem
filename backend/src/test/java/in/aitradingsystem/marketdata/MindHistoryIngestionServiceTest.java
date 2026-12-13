package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindHistoryIngestionServiceTest {
    @Test void excludesSpecialSessionsWithoutInventingRegularBars(){
        var calendar=org.mockito.Mockito.mock(MarketSessionCalendar.class);
        var special=LocalDate.of(2025,10,21);
        var regular=LocalDate.of(2025,10,23);
        var weekend=LocalDate.of(2026,11,8);
        var interval=HistoricalCandleInterval.FIVE_MINUTE;
        org.mockito.Mockito.when(calendar.expectedSessionDates(special,weekend,interval))
            .thenReturn(java.util.List.of(special,regular,weekend));
        var slots=java.util.stream.IntStream.range(0,75).mapToObj(i->new ExpectedCandleSlot(
            regular.atTime(9,15).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant().plusSeconds(i*300L),interval)).toList();
        org.mockito.Mockito.when(calendar.expectedSlots(regular,interval)).thenReturn(slots);
        org.mockito.Mockito.when(calendar.expectedSlots(weekend,interval)).thenReturn(java.util.List.of());
        assertEquals(java.util.List.of(regular),MindHistoryIngestionService.regularSessionDates(calendar,special,weekend));
    }
    @Test void exactlyTwentyFourCompletedMonthsNewestFirst(){
        var windows=MindHistoryIngestionService.windows(LocalDate.of(2026,12,13));
        assertEquals(24,windows.size());
        assertEquals(LocalDate.of(2026,11,1),windows.getFirst());
        assertEquals(LocalDate.of(2024,12,1),windows.getLast());
        assertEquals(24,windows.stream().distinct().count());
        assertEquals(100,MindHistoryIngestionService.TARGET);
        assertEquals(8,MindHistoryIngestionService.WORKERS);
    }
}
