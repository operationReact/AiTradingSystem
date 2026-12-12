package in.aitradingsystem.marketdata;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * Bounded synchronous preparation of one research window, using the existing
 * rights-gated session store. No Spring registration, scheduler, endpoint or
 * runtime activation. Stop on the first failed session; earlier successful
 * session transactions remain committed and retries preserve identical rows.
 */
final class SharedIntradayWindowCoordinator {
    private final SharedUpstoxIntradaySessionStore store;
    private final MarketSessionCalendar calendar;
    private final Clock clock;

    SharedIntradayWindowCoordinator(SharedUpstoxIntradaySessionStore store,
            MarketSessionCalendar calendar, Clock clock) {
        this.store=Objects.requireNonNull(store);
        this.calendar=Objects.requireNonNull(calendar);
        this.clock=Objects.requireNonNull(clock);
    }

    record Receipt(int expectedSessions,int completedSessions,long inserted,long unchanged) {}

    Receipt importWindow(long instrumentId,String key,LocalDate from,LocalDate through) {
        if(instrumentId<1 || key==null || !key.matches("NSE_EQ\\|[A-Z0-9]{12}")
                || from==null || through==null || from.isAfter(through)
                || ChronoUnit.DAYS.between(from,through)>=366
                || !through.isBefore(LocalDate.now(clock.withZone(ZoneId.of("Asia/Kolkata")))))
            throw rejected("INVALID_WINDOW");
        List<LocalDate> dates=List.copyOf(calendar.expectedSessionDates(from,through,
                HistoricalCandleInterval.FIVE_MINUTE));
        if(dates.size()<80 || dates.size()>366) throw rejected("INVALID_SESSION_COUNT");
        LocalDate previous=null;
        // Validate the entire calendar before making any provider request.
        for(var date:dates) {
            if(date.isBefore(from) || date.isAfter(through)
                    || (previous!=null && !date.isAfter(previous))
                    || calendar.expectedSlots(date,HistoricalCandleInterval.FIVE_MINUTE).size()!=75)
                throw rejected("INVALID_SESSION_CALENDAR");
            previous=date;
        }
        long inserted=0,unchanged=0;
        for(var date:dates) {
            var receipt=store.importSession(instrumentId,key,date);
            if(receipt.inserted()<0 || receipt.unchanged()<0
                    || (long)receipt.inserted()+receipt.unchanged()!=75)
                throw rejected("INVALID_SESSION_RECEIPT");
            inserted+=receipt.inserted();
            unchanged+=receipt.unchanged();
        }
        return new Receipt(dates.size(),dates.size(),inserted,unchanged);
    }

    private static MarketDataException rejected(String reason) {
        return new MarketDataException("SHARED_INTRADAY_WINDOW_REJECTED",reason);
    }
}
