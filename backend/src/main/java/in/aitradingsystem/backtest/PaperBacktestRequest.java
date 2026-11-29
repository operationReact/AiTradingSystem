package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Historical evaluation request. A missing or blank {@code strategyCode} selects the existing
 * SMA trend/volume path, so older clients keep their behaviour.
 */
public record PaperBacktestRequest(
    @Min(1) long instrumentId,
    @NotNull HistoricalCandleInterval interval,
    @NotNull LocalDate fromDate,
    @NotNull LocalDate toDate,
    @DecimalMin("10000") @DecimalMax("100000000") BigDecimal initialCapital,
    String strategyCode
) {
    public PaperBacktestRequest(long instrumentId, HistoricalCandleInterval interval, LocalDate fromDate,
                                LocalDate toDate, BigDecimal initialCapital) {
        this(instrumentId, interval, fromDate, toDate, initialCapital, null);
    }
}
