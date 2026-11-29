package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Historical evaluation request.
 *
 * <ul>
 *   <li>{@code strategyCode}: blank selects the existing SMA trend/volume path; any other value must be a
 *       registered scanner strategy code.</li>
 *   <li>{@code dataset}: blank or {@code MARKET_CANDLE} selects the shared {@code market_candle} store;
 *       {@code OWNER_PRIVATE_BROKER} selects the bound owner's broker history, fail-closed.</li>
 * </ul>
 * Older clients that omit both fields keep their behaviour.
 */
public record PaperBacktestRequest(
    @Min(1) long instrumentId,
    @NotNull HistoricalCandleInterval interval,
    @NotNull LocalDate fromDate,
    @NotNull LocalDate toDate,
    @DecimalMin("10000") @DecimalMax("100000000") BigDecimal initialCapital,
    String strategyCode,
    String dataset
) {
    public PaperBacktestRequest(long instrumentId, HistoricalCandleInterval interval, LocalDate fromDate,
                                LocalDate toDate, BigDecimal initialCapital, String strategyCode) {
        this(instrumentId, interval, fromDate, toDate, initialCapital, strategyCode, null);
    }

    public PaperBacktestRequest(long instrumentId, HistoricalCandleInterval interval, LocalDate fromDate,
                                LocalDate toDate, BigDecimal initialCapital) {
        this(instrumentId, interval, fromDate, toDate, initialCapital, null, null);
    }
}
