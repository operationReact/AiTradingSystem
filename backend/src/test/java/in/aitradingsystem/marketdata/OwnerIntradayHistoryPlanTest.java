package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OwnerIntradayHistoryPlanTest {
    private final LocalDate today=LocalDate.of(2026,11,29);

    @Test void blankDatesDoNotActivateHistoricalIntake() {
        assertEquals(0,OwnerIntradayHistoryPlan.parse("RELIANCE-EQ","FIVE_MINUTE","","",today).slots());
    }

    @Test void fullClosedRangeIsSplitIntoDisjointBoundedWindows() {
        var plan=OwnerIntradayHistoryPlan.parse("RELIANCE-EQ, TCS-EQ,RELIANCE-EQ",
            "FIVE_MINUTE,ONE_HOUR","2026-08-01","2026-11-28",today);
        assertEquals(List.of("RELIANCE-EQ","TCS-EQ"),plan.symbols());
        assertEquals(LocalDate.of(2026,8,1),plan.windows().getFirst().from());
        assertEquals(LocalDate.of(2026,11,28),plan.windows().getLast().through());
        assertEquals(9,plan.windows().size());
        assertEquals(36,plan.slots());
        for (int i=0;i<plan.windows().size();i++) {
            var window=plan.windows().get(i);
            assertFalse(window.through().isAfter(window.from().plusDays(13)));
            if(i>0) assertEquals(plan.windows().get(i-1).through().plusDays(1),window.from());
        }
    }

    @Test void rejectsIncompleteFutureOrUnboundedRanges() {
        for (var dates: List.of(List.of("2026-01-01",""),List.of("","2026-11-28"),
                List.of("2026-11-01","2026-11-29"),List.of("2024-01-01","2026-11-28"),
                List.of("2026-11-28","2026-11-01"))) {
            assertThrows(IllegalArgumentException.class,()->OwnerIntradayHistoryPlan.parse(
                "RELIANCE-EQ","FIVE_MINUTE",dates.get(0),dates.get(1),today));
        }
    }

    @Test void rejectsUnsupportedSymbolsAndIntervals() {
        assertThrows(IllegalArgumentException.class,()->OwnerIntradayHistoryPlan.parse(
            "NIFTY","FIVE_MINUTE","2026-11-01","2026-11-28",today));
        assertThrows(IllegalArgumentException.class,()->OwnerIntradayHistoryPlan.parse(
            "RELIANCE-EQ","ONE_MINUTE","2026-11-01","2026-11-28",today));
    }
}
