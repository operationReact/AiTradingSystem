package in.aitradingsystem.marketdata;

import java.time.LocalDate;
import java.util.List;

/**
 * Per-instrument daily-bar coverage and validity, used to decide whether a symbol's history is
 * trustworthy enough to feed the swing strategy engine. It is descriptive only: it never promotes or
 * mutates data. {@code notes} carries machine-readable flags (e.g. NO_CANDLES, STALE_VS_CALENDAR).
 */
public record DailyCoverageReport(
        long instrumentId,
        String tradingSymbol,
        String exchange,
        String interval,
        LocalDate firstDate,
        LocalDate lastDate,
        int barCount,
        int expectedTradingSessions,
        int missingSessions,
        int duplicateTimestamps,
        boolean chronological,
        int invalidOhlcBars,
        int zeroVolumeBars,
        boolean barsOnNonTradingDays,
        boolean staleVsCalendar,
        List<String> notes) {

    public DailyCoverageReport {
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** True only when the series is complete, ordered, valid and current against the exchange calendar. */
    public boolean readyForResearch() {
        return barCount > 0 && missingSessions == 0 && duplicateTimestamps == 0 && chronological
                && invalidOhlcBars == 0 && !barsOnNonTradingDays && !staleVsCalendar;
    }
}
