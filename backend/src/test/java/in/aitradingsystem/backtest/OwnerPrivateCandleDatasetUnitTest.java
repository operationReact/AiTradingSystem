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
    void unsupportedMinuteIntervalIsRejectedBeforeAnyRead() {
        var dataset = new OwnerPrivateCandleDataset(jdbc, calendar, "owner-sub");
        assertThatThrownBy(() -> dataset.load(nseInstrument(), HistoricalCandleInterval.ONE_MINUTE,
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
    @Test
    void zeroVolumeAndDuplicateSlotsDoNotCountAsCompleteSessions() {
        var day = LocalDate.of(2026, 11, 2);
        var t = java.time.Instant.parse("2026-11-02T03:45:00Z");
        var interval = HistoricalCandleInterval.FIVE_MINUTE;
        org.mockito.Mockito.when(calendar.expectedSlots(day, interval)).thenReturn(java.util.List.of(
            new in.aitradingsystem.marketdata.ExpectedCandleSlot(t, interval),
            new in.aitradingsystem.marketdata.ExpectedCandleSlot(t.plusSeconds(300), interval)));
        var dataset = new OwnerPrivateCandleDataset(jdbc, calendar, "owner-sub");
        var first = bar(t, 100);
        var zero = bar(t.plusSeconds(300), 0);
        var good = bar(t.plusSeconds(300), 100);
        var badVolume = dataset.coverage(java.util.List.of(first, zero), interval, day, day);
        assertThat(badVolume.sessionsComplete()).isZero();
        assertThat(badVolume.incompleteSessions()).containsExactly(day);
        assertThat(badVolume.zeroVolumeCandles()).isEqualTo(1);
        var duplicate = dataset.coverage(java.util.List.of(first, first), interval, day, day);
        assertThat(duplicate.sessionsComplete()).isZero();
        assertThat(duplicate.missingSlots()).isEqualTo(1);
        assertThat(duplicate.unexpectedCandles()).isEqualTo(1);
        assertThat(dataset.coverage(java.util.List.of(first, good), interval, day, day).sessionsComplete()).isEqualTo(1);
    }

    private static in.aitradingsystem.marketdata.MarketCandle bar(java.time.Instant at, long volume) {
        var instrument=nseInstrument();
        var price=java.math.BigDecimal.valueOf(100);
        return new in.aitradingsystem.marketdata.MarketCandle(0L, instrument.id(),
            instrument.exchange(), instrument.tradingSymbol(), instrument.symbolToken(),
            instrument.catalogueVersion(), "FIVE_MINUTE", at,
            price,price,price,price,volume,"OWNER_PRIVATE_BROKER",at.plusSeconds(300));
    }
}
