package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindHistoryIngestionServiceTest {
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
