package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import in.aitradingsystem.marketdata.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MindHistoryExtendedReplayTest {
    private static final LocalDate FROM=MindHistoryPreliminaryReplay.EXTENDED_FROM;
    private static final LocalDate THROUGH=MindHistoryPreliminaryReplay.EXTENDED_THROUGH;
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");

    private static List<LocalDate> fixture(){
        var dates=new ArrayList<LocalDate>();
        dates.add(FROM);
        for(int i=1;i<199;i++)dates.add(FROM.plusDays(i));
        dates.add(THROUGH);
        // The common calendar deliberately excludes the short 21 October 2025 session.
        dates.remove(LocalDate.of(2025,10,21));
        dates.add(dates.size()-1,FROM.plusDays(200));
        return List.copyOf(dates);
    }
    private static MarketSessionCalendar calendar(List<LocalDate> dates){
        var calendar=mock(MarketSessionCalendar.class);
        when(calendar.expectedSessionDates(FROM,THROUGH,INTERVAL)).thenReturn(dates);
        for(var d:dates){
            var open=d.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
            var slots=java.util.stream.IntStream.range(0,75)
                    .mapToObj(i->new ExpectedCandleSlot(open.plusSeconds(300L*i),INTERVAL)).toList();
            when(calendar.expectedSlots(d,INTERVAL)).thenReturn(slots);
        }
        return calendar;
    }
    @Test void frozenCohortRequiresExactlyTwoHundredRegularSessions(){
        var dates=fixture();
        assertEquals(200,dates.size());
        assertEquals(dates,MindHistoryPreliminaryReplay.extendedDates(calendar(dates)));
        assertEquals(100,MindHistoryPreliminaryReplay.EXTENDED_DEVELOPMENT);
        assertEquals(100,MindHistoryPreliminaryReplay.EXTENDED_SESSIONS-MindHistoryPreliminaryReplay.EXTENDED_DEVELOPMENT);
        assertThrows(UnsupportedOperationException.class,()->MindHistoryPreliminaryReplay.extendedDates(calendar(dates)).add(THROUGH));
    }
    @Test void missingSessionOrChangedBoundaryNeverSilentlyMovesCohort(){
        var dates=new ArrayList<>(fixture());
        dates.remove(40);
        assertTrue(MindHistoryPreliminaryReplay.extendedDates(calendar(dates)).isEmpty());
        dates=new ArrayList<>(fixture());dates.set(0,FROM.plusDays(1));
        assertTrue(MindHistoryPreliminaryReplay.extendedDates(calendar(dates)).isEmpty());
        dates=new ArrayList<>(fixture());dates.set(dates.size()-1,THROUGH.minusDays(1));
        assertTrue(MindHistoryPreliminaryReplay.extendedDates(calendar(dates)).isEmpty());
    }
}
