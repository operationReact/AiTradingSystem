package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/** Exchange hours for the owner-private RELIANCE-EQ five-minute research cohort. */
public final class RelianceContinuousSession {
    // NSE/CMTR/74466 introduced the 15:15 close for auction-eligible stocks.
    // NSE/CMTR/77355 and NSE/CMTR/77754 moved continuous close back to 15:30.
    private static final LocalDate FIRST_AUCTION = LocalDate.of(2026, 8, 3);
    private static final LocalDate REVISED_AUCTION = LocalDate.of(2026, 12, 7);
    private static final LocalTime SHORT_CLOSE = LocalTime.of(15, 15);
    private static final LocalTime REGULAR_CLOSE = LocalTime.of(15, 30);

    private RelianceContinuousSession() {}

    public static int fiveMinuteBars(LocalDate date) {
        return shortened(date) ? 72 : 75;
    }

    public static List<ExpectedCandleSlot> expectedSlots(MarketSessionCalendar calendar, LocalDate date) {
        var slots = calendar.expectedSlots(date, HistoricalCandleInterval.FIVE_MINUTE);
        int count = fiveMinuteBars(date);
        if (slots.size() == count || (count == 72 && slots.size() == 75)) {
            return slots.subList(0, count);
        }
        return List.of();
    }

    static boolean isAuctionTime(LocalDate date, LocalTime time) {
        if (date.isBefore(FIRST_AUCTION)) {
            return false;
        }
        boolean shortDay = shortened(date);
        var start = shortDay ? SHORT_CLOSE : REGULAR_CLOSE;
        var end = shortDay ? LocalTime.of(15, 35) : LocalTime.of(15, 50);
        return !time.isBefore(start) && time.isBefore(end);
    }

    private static boolean shortened(LocalDate date) {
        return !date.isBefore(FIRST_AUCTION) && date.isBefore(REVISED_AUCTION);
    }
}
