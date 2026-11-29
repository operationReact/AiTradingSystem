package in.aitradingsystem.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Bounded, non-persisting preview of provider daily candles. It verifies response shape, chronology
 * and requested date range; it does not certify exchange-session coverage or adjusted-price provenance.
 */
public record DailyCandlePreview(
        long instrumentId,
        String exchange,
        String tradingSymbol,
        String interval,
        LocalDate fromDate,
        LocalDate toDate,
        String source,
        boolean persisted,
        int candleCount,
        String validationStatus,
        List<Candle> candles) {

    public DailyCandlePreview {
        candles = List.copyOf(candles);
    }

    public record Candle(
            Instant candleTime,
            BigDecimal open,
            BigDecimal high,
            BigDecimal low,
            BigDecimal close,
            long volume) {}
}
