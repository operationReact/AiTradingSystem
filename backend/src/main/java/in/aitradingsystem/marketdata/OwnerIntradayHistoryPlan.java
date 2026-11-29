package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Explicit, bounded, owner-private historical intake. Blank dates leave it disabled. */
record OwnerIntradayHistoryPlan(List<String> symbols, List<HistoricalCandleInterval> intervals,
                                List<Window> windows) {
    record Window(LocalDate from, LocalDate through) {}

    static OwnerIntradayHistoryPlan parse(String symbols, String intervals, String from,
                                          String through, LocalDate today) {
        boolean noStart = from == null || from.isBlank();
        boolean noEnd = through == null || through.isBlank();
        if (noStart && noEnd) return new OwnerIntradayHistoryPlan(List.of(), List.of(), List.of());
        if (noStart || noEnd) throw new IllegalArgumentException("Both private history dates are required");
        LocalDate start = LocalDate.parse(from.trim());
        LocalDate end = LocalDate.parse(through.trim());
        if (end.isBefore(start) || !end.isBefore(today) || ChronoUnit.DAYS.between(start, end) >= 366) {
            throw new IllegalArgumentException("Private history must be a closed range of at most 366 calendar days");
        }
        List<String> universe = Arrays.stream(symbols.split(",", -1)).map(String::trim).distinct().toList();
        if (universe.isEmpty() || universe.size() > 20 ||
                universe.stream().anyMatch(s -> !s.matches("[A-Z0-9&._-]{1,96}-EQ"))) {
            throw new IllegalArgumentException("Private history requires 1-20 exact NSE equity symbols");
        }
        List<HistoricalCandleInterval> requested = Arrays.stream(intervals.split(",", -1))
                .map(String::trim).map(HistoricalCandleInterval::valueOf).distinct().toList();
        if (requested.isEmpty() || requested.stream().anyMatch(i ->
                i != HistoricalCandleInterval.FIVE_MINUTE && i != HistoricalCandleInterval.ONE_HOUR)) {
            throw new IllegalArgumentException("Only stored FIVE_MINUTE and ONE_HOUR intervals are supported");
        }
        var windows = new ArrayList<Window>();
        for (LocalDate cursor = start; !cursor.isAfter(end); ) {
            LocalDate last = cursor.plusDays(13);
            if (last.isAfter(end)) last = end;
            windows.add(new Window(cursor, last));
            cursor = last.plusDays(1);
        }
        return new OwnerIntradayHistoryPlan(universe, requested, List.copyOf(windows));
    }

    int slots() { return symbols.size() * intervals.size() * windows.size(); }
}
