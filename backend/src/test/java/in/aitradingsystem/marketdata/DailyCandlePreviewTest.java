package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Contract for the read-only daily preview: real-source routing, bounds, and no persistence. */
class DailyCandlePreviewTest {
    private static final LocalDate FROM = LocalDate.of(2026, 11, 23);
    private static final LocalDate TO = LocalDate.of(2026, 11, 27);

    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final MarketDataProvider fallbackProvider = mock(MarketDataProvider.class);
    private final MarketDataRepository repository = mock(MarketDataRepository.class);
    private final DailyPreviewSource previewSource = mock(DailyPreviewSource.class);

    private Instrument reliance(String exchange, String symbol) {
        return new Instrument(417378L, "NSE_CM", exchange, "2885", symbol, "Reliance", "EQ",
                null, null, 1, new BigDecimal("0.05"), UUID.fromString("00000000-0000-0000-0000-000000000011"));
    }

    private HistoricalCandleService service() {
        HistoricalCandleService s = new HistoricalCandleService(instruments, fallbackProvider,
                new HistoricalCandleParser(), repository, 366, 5);
        s.setDailyPreviewSource(previewSource);
        return s;
    }

    private static HistoricalCandleParser.CandleValues bar(Instant t) {
        return new HistoricalCandleParser.CandleValues(t, new BigDecimal("100"), new BigDecimal("105"),
                new BigDecimal("99"), new BigDecimal("103"), 1000L);
    }

    @Test
    void previewUsesPreviewSourceAndNeverPersists() {
        when(instruments.requireActiveInstrument(417378L)).thenReturn(reliance("NSE", "RELIANCE-EQ"));
        when(previewSource.source()).thenReturn("ANGEL_ONE_APP_SESSION");
        when(previewSource.dailyCandles(eq("NSE"), eq("2885"), anyString(), anyString()))
                .thenReturn(List.of(bar(Instant.parse("2026-11-23T03:45:00Z")),
                        bar(Instant.parse("2026-11-24T03:45:00Z"))));

        DailyCandlePreview preview = service().previewDaily(417378L, FROM, TO);

        assertThat(preview.persisted()).isFalse();
        assertThat(preview.source()).isEqualTo("ANGEL_ONE_APP_SESSION");
        assertThat(preview.candleCount()).isEqualTo(2);
        assertThat(preview.validationStatus()).isEqualTo("STRUCTURALLY_VALID");
        verify(previewSource).dailyCandles("NSE", "2885", "2026-11-23 00:00", "2026-11-27 23:59");
        verifyNoInteractions(repository);
        verify(fallbackProvider, never()).historicalCandles(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void dailyUsesFullCalendarDayBoundsAndIntradayKeepsSessionBounds() {
        assertThat(HistoricalCandleService.providerTimestamp(
                HistoricalCandleInterval.ONE_DAY, FROM, true)).isEqualTo("2026-11-23 00:00");
        assertThat(HistoricalCandleService.providerTimestamp(
                HistoricalCandleInterval.ONE_DAY, TO, false)).isEqualTo("2026-11-27 23:59");
        assertThat(HistoricalCandleService.providerTimestamp(
                HistoricalCandleInterval.FIVE_MINUTE, FROM, true)).isEqualTo("2026-11-23 09:15");
        assertThat(HistoricalCandleService.providerTimestamp(
                HistoricalCandleInterval.FIVE_MINUTE, TO, false)).isEqualTo("2026-11-27 15:30");
    }

    @Test
    void emptyProviderWindowIsReportedWithoutCandles() {
        when(instruments.requireActiveInstrument(417378L)).thenReturn(reliance("NSE", "RELIANCE-EQ"));
        when(previewSource.source()).thenReturn("ANGEL_ONE_APP_SESSION");
        when(previewSource.dailyCandles(anyString(), anyString(), anyString(), anyString())).thenReturn(List.of());

        DailyCandlePreview preview = service().previewDaily(417378L, FROM, TO);

        assertThat(preview.candleCount()).isZero();
        assertThat(preview.validationStatus()).isEqualTo("NO_CANDLES");
        verifyNoInteractions(repository);
    }

    @Test
    void providerFailureIsPropagatedWithItsStableCodeOnly() {
        when(instruments.requireActiveInstrument(417378L)).thenReturn(reliance("NSE", "RELIANCE-EQ"));
        when(previewSource.dailyCandles(anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new MarketDataException("PROVIDER_NOT_CONFIGURED", "Application market feed is not configured"));

        assertThatThrownBy(() -> service().previewDaily(417378L, FROM, TO))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PROVIDER_NOT_CONFIGURED"));
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsWindowsLongerThanTenCalendarDays() {
        assertThatThrownBy(() -> service().previewDaily(417378L, LocalDate.of(2026, 11, 15), LocalDate.of(2026, 11, 25)))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PREVIEW_RANGE_TOO_LARGE"));
        verifyNoInteractions(previewSource);
    }

    @Test
    void rejectsNonNseEquityBeforeAnyProviderCall() {
        when(instruments.requireActiveInstrument(anyLong())).thenReturn(reliance("BSE", "RELIANCE"));

        assertThatThrownBy(() -> service().previewDaily(417378L, FROM, TO))
                .isInstanceOfSatisfying(MarketDataException.class,
                        ex -> assertThat(ex.code()).isEqualTo("PREVIEW_NSE_EQUITY_ONLY"));
        verifyNoInteractions(previewSource, fallbackProvider, repository);
    }
}
