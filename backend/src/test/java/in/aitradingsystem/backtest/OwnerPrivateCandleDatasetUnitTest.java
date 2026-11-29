package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Fail-closed owner access, checked before any database access. */
class OwnerPrivateCandleDatasetUnitTest {
    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final MarketSessionCalendar calendar = mock(MarketSessionCalendar.class);

    private static Instrument nseInstrument() {
        return new Instrument(1L, "NSE", "NSE", "owner-token", "OWNER-EQ", "Owner", "EQ",
            null, null, 1, java.math.BigDecimal.valueOf(0.05), java.util.UUID.randomUUID());
    }

    @Test
    void unboundOwnerIsRefusedBeforeAnyRead() {
        var dataset = new OwnerPrivateCandleDataset(jdbc, calendar, "");
        assertThat(dataset.bound()).isFalse();
        assertThatThrownBy(() -> dataset.load(nseInstrument(), HistoricalCandleInterval.FIVE_MINUTE,
                LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 2)))
            .isInstanceOfSatisfying(BacktestException.class,
                ex -> assertThat(ex.code()).isEqualTo("DATASET_NOT_AUTHORIZED"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void nullOwnerBindingAlsoFailsClosed() {
        var dataset = new OwnerPrivateCandleDataset(jdbc, calendar, null);
        assertThat(dataset.bound()).isFalse();
    }

    @Test
    void dailyIntervalIsNeverSubstitutedAndNoReadHappens() {
        var dataset = new OwnerPrivateCandleDataset(jdbc, calendar, "owner-sub");
        assertThatThrownBy(() -> dataset.load(nseInstrument(), HistoricalCandleInterval.ONE_DAY,
                LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 2)))
            .isInstanceOfSatisfying(BacktestException.class,
                ex -> assertThat(ex.code()).isEqualTo("DATASET_INTERVAL_NOT_AVAILABLE"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void onlyKnownDatasetNamesAreAccepted() {
        assertThat(OwnerPrivateCandleDataset.isKnownDataset(null)).isTrue();
        assertThat(OwnerPrivateCandleDataset.isKnownDataset("")).isTrue();
        assertThat(OwnerPrivateCandleDataset.isKnownDataset("MARKET_CANDLE")).isTrue();
        assertThat(OwnerPrivateCandleDataset.isKnownDataset("OWNER_PRIVATE_BROKER")).isTrue();
        assertThat(OwnerPrivateCandleDataset.isKnownDataset("owner_private_broker")).isFalse();
        assertThat(OwnerPrivateCandleDataset.isKnownDataset("market_candle")).isFalse();
    }
}
