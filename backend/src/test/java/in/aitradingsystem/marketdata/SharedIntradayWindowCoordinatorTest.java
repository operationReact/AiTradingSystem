package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SharedIntradayWindowCoordinatorTest {
    private static final LocalDate FROM=LocalDate.of(2026,1,1);
    private static final LocalDate THROUGH=FROM.plusDays(159);
    private static final String KEY="NSE_EQ|INE002A01018";
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private final SharedUpstoxIntradaySessionStore store=mock(SharedUpstoxIntradaySessionStore.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final SharedIntradayWindowCoordinator coordinator=new SharedIntradayWindowCoordinator(
            store,calendar,Clock.fixed(Instant.parse("2026-11-11T08:00:00Z"),ZoneOffset.UTC));
    private final List<LocalDate> dates=IntStream.range(0,80)
            .mapToObj(i->FROM.plusDays(i*2L)).toList();

    @BeforeEach void setup() {
        when(calendar.expectedSessionDates(FROM,THROUGH,INTERVAL)).thenReturn(dates);
        when(calendar.expectedSlots(any(LocalDate.class),eq(INTERVAL)))
                .thenReturn(java.util.Collections.nCopies(75,mock(ExpectedCandleSlot.class)));
        when(store.importSession(eq(1L),eq(KEY),any(LocalDate.class)))
                .thenReturn(new SharedUpstoxIntradaySessionStore.Receipt(75,0));
    }

    @Test void completesEightySessionsInOrderAndReportsExactCounts() {
        when(store.importSession(1L,KEY,dates.getFirst()))
                .thenReturn(new SharedUpstoxIntradaySessionStore.Receipt(0,75));
        var result=coordinator.importWindow(1L,KEY,FROM,THROUGH);
        assertThat(result.expectedSessions()).isEqualTo(80);
        assertThat(result.completedSessions()).isEqualTo(80);
        assertThat(result.inserted()).isEqualTo(5925);
        assertThat(result.unchanged()).isEqualTo(75);
        var order=inOrder(store);
        for(var date:dates) order.verify(store).importSession(1L,KEY,date);
        verifyNoMoreInteractions(store);
    }

    @Test void invalidCalendarFailsBeforeAnyDownload() {
        when(calendar.expectedSlots(dates.getLast(),INTERVAL)).thenReturn(List.of());
        assertThatThrownBy(()->coordinator.importWindow(1L,KEY,FROM,THROUGH))
                .isInstanceOf(MarketDataException.class);
        verifyNoInteractions(store);
    }

    @Test void failureStopsWithoutAttemptingLaterDates() {
        when(store.importSession(1L,KEY,dates.get(1)))
                .thenThrow(new MarketDataException("TEST","SOURCE_REJECTED"));
        assertThatThrownBy(()->coordinator.importWindow(1L,KEY,FROM,THROUGH))
                .isInstanceOf(MarketDataException.class);
        verify(store).importSession(1L,KEY,dates.get(0));
        verify(store).importSession(1L,KEY,dates.get(1));
        verifyNoMoreInteractions(store);
    }

    @Test void insufficientHistoryFailsBeforeAnyDownload() {
        when(calendar.expectedSessionDates(FROM,THROUGH,INTERVAL))
                .thenReturn(dates.subList(0,79));
        assertThatThrownBy(()->coordinator.importWindow(1L,KEY,FROM,THROUGH))
                .isInstanceOf(MarketDataException.class);
        verifyNoInteractions(store);
    }
}
