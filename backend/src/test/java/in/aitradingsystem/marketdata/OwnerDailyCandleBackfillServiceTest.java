package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OwnerDailyCandleBackfillServiceTest {
    private static final long INSTRUMENT_ID = 417378L;
    private static final LocalDate FROM = LocalDate.of(2026, 11, 23);
    private static final LocalDate TO = LocalDate.of(2026, 11, 27);

    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final HistoricalCandleService historical = mock(HistoricalCandleService.class);
    private final AppAngelOneMarketFeedService appFeed = mock(AppAngelOneMarketFeedService.class);
    private final HistoricalCandleParser parser = new HistoricalCandleParser();
    private final OwnerDailyCandleBackfillService service =
            new OwnerDailyCandleBackfillService(instruments, historical, appFeed, parser);

    private Instrument instrument(String exchange, String symbol) {
        return new Instrument(INSTRUMENT_ID, "NSE_CM", exchange, "2885", symbol, "Reliance", "EQ",
                null, null, 1, new BigDecimal("0.05"),
                UUID.fromString("00000000-0000-0000-0000-000000000011"));
    }

    @Test
    void usesOwnerAppSessionAndOnlyOneDayForBoundedNseEquityBackfill() {
        var expected = mock(CandleBackfillRun.class);
        when(appFeed.available()).thenReturn(true);
        when(instruments.requireActiveInstrument(INSTRUMENT_ID))
                .thenReturn(instrument("NSE", "RELIANCE-EQ"));
        when(historical.startWithProvider(eq(INSTRUMENT_ID), eq(HistoricalCandleInterval.ONE_DAY),
                eq(FROM), eq(TO), any(MarketDataProvider.class))).thenReturn(expected);

        CandleBackfillRun actual = service.start(INSTRUMENT_ID, FROM, TO);

        assertThat(actual).isSameAs(expected);
        ArgumentCaptor<MarketDataProvider> source = ArgumentCaptor.forClass(MarketDataProvider.class);
        verify(historical).startWithProvider(eq(INSTRUMENT_ID), eq(HistoricalCandleInterval.ONE_DAY),
                eq(FROM), eq(TO), source.capture());
        assertThat(source.getValue().source()).isEqualTo("ANGEL_ONE_SMARTAPI");
    }

    @Test
    void rejectsMoreThanTenCalendarDaysBeforeProviderOrPersistence() {
        when(appFeed.available()).thenReturn(true);

        assertThatThrownBy(() -> service.start(INSTRUMENT_ID,
                LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 20)))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("DATE_RANGE_TOO_LARGE"));
        verify(historical, never()).startWithProvider(anyLong(),
                any(HistoricalCandleInterval.class), any(LocalDate.class), any(LocalDate.class),
                any(MarketDataProvider.class));
    }

    @Test
    void rejectsNonNseEquityBeforeProviderOrPersistence() {
        when(appFeed.available()).thenReturn(true);
        when(instruments.requireActiveInstrument(INSTRUMENT_ID))
                .thenReturn(instrument("BSE", "RELIANCE"));

        assertThatThrownBy(() -> service.start(INSTRUMENT_ID, FROM, TO))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PREVIEW_NSE_EQUITY_ONLY"));
        verify(historical, never()).startWithProvider(anyLong(),
                any(HistoricalCandleInterval.class), any(LocalDate.class), any(LocalDate.class),
                any(MarketDataProvider.class));
    }

    @Test
    void failsClosedWhenSsmBackedAppFeedIsUnavailable() {
        when(appFeed.available()).thenReturn(false);

        assertThatThrownBy(() -> service.start(INSTRUMENT_ID, FROM, TO))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PROVIDER_NOT_CONFIGURED"));
        verify(instruments, never()).requireActiveInstrument(anyLong());
        verify(historical, never()).startWithProvider(anyLong(),
                any(HistoricalCandleInterval.class), any(LocalDate.class), any(LocalDate.class),
                any(MarketDataProvider.class));
    }
}
