package in.aitradingsystem.mind;

import static org.junit.jupiter.api.Assertions.*;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class MindHomeServiceTest {
    @Test void peakCapitalTracksMostMoneyInTradesAtOnce() {
        // Buy 10,000 and 5,000; sell the first for 11,000 with +1,000 profit (frees 10,000); buy 8,000.
        var rows = List.of(new long[]{1, 10_000, 0}, new long[]{1, 5_000, 0},
            new long[]{-1, 11_000, 1_000}, new long[]{1, 8_000, 0});
        assertEquals(15_000L, MindHomeService.peak(rows));
        assertNull(MindHomeService.peak(List.of()));
    }

    @Test void nextOpenSkipsWeekendsAndPastOpen() {
        java.util.function.Predicate<LocalDate> weekdays = d -> d.getDayOfWeek() != DayOfWeek.SATURDAY
            && d.getDayOfWeek() != DayOfWeek.SUNDAY;
        // Sunday 20 Dec 2026, 18:30 IST -> Monday 21 Dec 09:15 IST.
        assertEquals(Instant.parse("2026-12-21T03:45:00Z"),
            MindHomeService.nextOpen(Instant.parse("2026-12-20T13:00:00Z"), weekdays));
        // Monday 08:00 IST -> same day 09:15.
        assertEquals(Instant.parse("2026-12-21T03:45:00Z"),
            MindHomeService.nextOpen(Instant.parse("2026-12-21T02:30:00Z"), weekdays));
        // Monday 10:00 IST -> Tuesday 09:15.
        assertEquals(Instant.parse("2026-12-22T03:45:00Z"),
            MindHomeService.nextOpen(Instant.parse("2026-12-21T04:30:00Z"), weekdays));
    }

    @Test void curveIsCumulativeAndBounded() {
        var t0 = Instant.parse("2026-12-18T04:00:00Z");
        var closes = List.of(new MindHomeService.Close(null, t0.plusSeconds(60), -50, 1000),
            new MindHomeService.Close(null, t0, 100, 1000), new MindHomeService.Close(null, t0.plusSeconds(120), 25, 1000));
        assertEquals(List.of(100L, 50L, 75L), MindHomeService.curve(closes));
        var many = new java.util.ArrayList<MindHomeService.Close>();
        for (int i = 0; i < 200; i++) many.add(new MindHomeService.Close(null, t0.plusSeconds(i), 1, 10));
        var c = MindHomeService.curve(many);
        assertEquals(60, c.size());
        assertEquals(1L, c.getFirst());
        assertEquals(200L, c.getLast());
    }

    @Test void rMultipleIsNetPnlOverPlannedRisk() {
        var t0 = Instant.parse("2026-12-18T04:00:00Z");
        assertEquals(2.0, new MindHomeService.Close(null, t0, 100_000, 1, 50_000L).r());
        assertEquals(-1.04, new MindHomeService.Close(null, t0, -52_000, 1, 50_000L).r());
        assertNull(new MindHomeService.Close(null, t0, 100, 1).r());
    }
}
