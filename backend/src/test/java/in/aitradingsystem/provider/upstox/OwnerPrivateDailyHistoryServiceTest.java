package in.aitradingsystem.provider.upstox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnerPrivateDailyHistoryServiceTest {
    private static final String OWNER = "owner-subject-1";
    private static final String SYMBOL = "RELIANCE-EQ";
    private static final String ISIN = "INE002A01018";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    private static final Instant SESSION_OPEN = Instant.parse("2026-12-01T03:45:00Z");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);
    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final UpstoxAnalyticsSource source = mock(UpstoxAnalyticsSource.class);
    private final UpstoxNseEquityIsinSource isinSource = mock(UpstoxNseEquityIsinSource.class);
    private final OwnerPrivateDailyHistoryRepository archive = mock(OwnerPrivateDailyHistoryRepository.class);
    private final MarketSessionCalendar calendar = mock(MarketSessionCalendar.class);

    private OwnerPrivateDailyHistoryService service() {
        return new OwnerPrivateDailyHistoryService(instruments, source, isinSource,
                archive, calendar, CLOCK, OWNER, true);
    }

    private Instrument instrument() {
        return new Instrument(17, "NSE_CM", "NSE", "2885", SYMBOL, "Reliance Industries",
                "EQ", null, null, 1, BigDecimal.ONE, UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"));
    }

    private UpstoxAnalyticsSource.Candle candle(LocalDate day) {
        return new UpstoxAnalyticsSource.Candle(day.atTime(0, 0).toInstant(ZoneOffset.UTC),
                new BigDecimal("100"), new BigDecimal("105"), new BigDecimal("99"),
                new BigDecimal("104"), 1000, 0);
    }

    private UpstoxAnalyticsSource.HistoricalCandleBatch batch(
            List<UpstoxAnalyticsSource.Candle> candles) {
        return new UpstoxAnalyticsSource.HistoricalCandleBatch(candles, 0);
    }

    private void baseSuccess() {
        when(source.enabled()).thenReturn(true);
        when(instruments.requireActiveInstrument(17)).thenReturn(instrument());
        when(isinSource.resolve("NSE", SYMBOL)).thenReturn(Optional.of(ISIN));
        when(archive.claim(OWNER, ISIN, DAY, DAY, CLOCK.instant())).thenReturn(true);
        when(calendar.expectedSlots(DAY, HistoricalCandleInterval.ONE_DAY))
                .thenReturn(List.of(new ExpectedCandleSlot(SESSION_OPEN, HistoricalCandleInterval.ONE_DAY)));
        when(calendar.expectedSessionDates(DAY, DAY, HistoricalCandleInterval.ONE_DAY))
                .thenReturn(List.of(DAY));
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(batch(List.of(candle(DAY))));
        when(archive.count(OWNER, ISIN, DAY, DAY)).thenReturn(1L);
    }

    @Test
    void storesOnlyOwnerPrivateDailyBarsAndReturnsCoverageMetadata() {
        baseSuccess();
        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.source()).isEqualTo("UPSTOX_OWNER_PRIVATE");
        assertThat(result.complete()).isTrue();
        assertThat(result.expectedSessions()).isEqualTo(1);
        assertThat(result.receivedSessions()).isEqualTo(1);
        assertThat(result.storedCandles()).isEqualTo(1);
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(true), eq(null));
    }

    @Test
    void incompleteProviderCoverageIsPersistedAsIncompleteNotFilled() {
        baseSuccess();
        LocalDate second = DAY.plusDays(1);
        when(calendar.expectedSlots(second, HistoricalCandleInterval.ONE_DAY))
                .thenReturn(List.of(new ExpectedCandleSlot(SESSION_OPEN.plusSeconds(86_400),
                        HistoricalCandleInterval.ONE_DAY)));
        when(calendar.expectedSessionDates(DAY, second, HistoricalCandleInterval.ONE_DAY))
                .thenReturn(List.of(DAY, second));
        when(archive.claim(OWNER, ISIN, DAY, second, CLOCK.instant())).thenReturn(true);
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, second))
                .thenReturn(batch(List.of(candle(DAY))));
        when(archive.count(OWNER, ISIN, DAY, second)).thenReturn(1L);

        var result = service().acquire(OWNER, 17, DAY, second);

        assertThat(result.complete()).isFalse();
        assertThat(result.status()).isEqualTo("INCOMPLETE");
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(second),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(2), eq(false), eq(null));
    }

    @Test
    void outOfCalendarProviderSessionIsExcludedWhileVerifiedSessionsAreRetained() {
        baseSuccess();
        LocalDate unexpected = DAY.plusDays(1);
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(batch(List.of(candle(DAY), candle(unexpected))));

        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.complete()).isFalse();
        assertThat(result.status()).isEqualTo("INCOMPLETE");
        assertThat(result.receivedSessions()).isEqualTo(1);
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(false),
                eq("UPSTOX_DAILY_SESSION_MISMATCH"));
    }

    @Test
    void invalidProviderRowsAreExcludedAndWindowRemainsIncomplete() {
        baseSuccess();
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(new UpstoxAnalyticsSource.HistoricalCandleBatch(
                        List.of(candle(DAY)), 1));

        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.complete()).isFalse();
        assertThat(result.status()).isEqualTo("INCOMPLETE");
        assertThat(result.receivedSessions()).isEqualTo(1);
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(false),
                eq("UPSTOX_INVALID_CANDLES"));
    }

    @Test
    void zeroVolumeProviderSessionIsRetainedButNotMarkedResearchReady() {
        baseSuccess();
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(batch(List.of(new UpstoxAnalyticsSource.Candle(SESSION_OPEN,
                        new BigDecimal("100"), new BigDecimal("105"), new BigDecimal("99"),
                        new BigDecimal("104"), 0, 0))));

        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.receivedSessions()).isEqualTo(1);
        assertThat(result.complete()).isFalse();
        assertThat(result.status()).isEqualTo("INCOMPLETE");
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(false), eq(null));
    }

    @Test
    void identicalDuplicateProviderRowsAreDeduplicatedBySession() {
        baseSuccess();
        var duplicate = new UpstoxAnalyticsSource.Candle(SESSION_OPEN.plusSeconds(60),
                new BigDecimal("100.00"), new BigDecimal("105.0"), new BigDecimal("99.00"),
                new BigDecimal("104.000"), 1000, 0);
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(batch(List.of(candle(DAY), duplicate)));

        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.complete()).isTrue();
        assertThat(result.receivedSessions()).isEqualTo(1);
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(true), eq(null));
    }

    @Test
    void conflictingDuplicateProviderRowsExcludeOnlyAmbiguousSessionAndRecordQualityCode() {
        baseSuccess();
        var conflict = new UpstoxAnalyticsSource.Candle(SESSION_OPEN.plusSeconds(60),
                new BigDecimal("101"), new BigDecimal("106"), new BigDecimal("98"),
                new BigDecimal("103"), 1200, 0);
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, DAY, DAY))
                .thenReturn(batch(List.of(candle(DAY), conflict)));
        when(archive.count(OWNER, ISIN, DAY, DAY)).thenReturn(0L);

        var result = service().acquire(OWNER, 17, DAY, DAY);

        assertThat(result.complete()).isFalse();
        assertThat(result.status()).isEqualTo("INCOMPLETE");
        assertThat(result.receivedSessions()).isZero();
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(DAY), eq(DAY),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1), eq(false),
                eq("UPSTOX_DUPLICATE_SESSION_CONFLICT"));
    }

    @Test
    void decadeWindowCanPersistMoreThanOneThousandDailySessions() {
        LocalDate from = LocalDate.of(2010, 1, 1);
        LocalDate through = from.plusDays(1099);
        List<LocalDate> sessions = java.util.stream.IntStream.rangeClosed(0, 1099)
                .mapToObj(from::plusDays).toList();
        List<UpstoxAnalyticsSource.Candle> candles = sessions.stream().map(this::candle).toList();
        when(source.enabled()).thenReturn(true);
        when(instruments.requireActiveInstrument(17)).thenReturn(instrument());
        when(isinSource.resolve("NSE", SYMBOL)).thenReturn(Optional.of(ISIN));
        when(archive.claim(OWNER, ISIN, from, through, CLOCK.instant())).thenReturn(true);
        when(calendar.expectedSessionDates(from, through, HistoricalCandleInterval.ONE_DAY))
                .thenReturn(sessions);
        when(calendar.expectedSlots(any(LocalDate.class), eq(HistoricalCandleInterval.ONE_DAY)))
                .thenReturn(List.of(new ExpectedCandleSlot(SESSION_OPEN,
                        HistoricalCandleInterval.ONE_DAY)));
        when(source.historicalEquityCandleBatch("NSE_EQ|" + ISIN, "days", 1, from, through))
                .thenReturn(batch(candles));
        when(archive.count(OWNER, ISIN, from, through)).thenReturn(1100L);

        var result = service().acquire(OWNER, 17, from, through);

        assertThat(result.complete()).isTrue();
        assertThat(result.receivedSessions()).isEqualTo(1100);
        verify(archive).finish(eq(OWNER), eq(instrument()), eq(ISIN), eq(from), eq(through),
                eq(CLOCK.instant()), eq(CLOCK.instant()), anyList(), eq(1100), eq(true), eq(null));
    }

    @Test
    void rejectsNonOwnerBeforeReadingBrokerOrDatabase() {
        assertThatThrownBy(() -> service().acquire("another-subject", 17, DAY, DAY))
                .isInstanceOf(OwnerPrivateDailyHistoryService.DailyHistoryException.class)
                .hasMessage("OWNER_NOT_AUTHORIZED");
        verifyNoInteractions(instruments, source, isinSource, archive, calendar);
    }

    @Test
    void disabledPrivateRetentionGatePreventsAnySourceOrDatabaseUse() {
        var disabled = new OwnerPrivateDailyHistoryService(instruments, source, isinSource,
                archive, calendar, CLOCK, OWNER, false);

        assertThatThrownBy(() -> disabled.acquire(OWNER, 17, DAY, DAY))
                .isInstanceOf(OwnerPrivateDailyHistoryService.DailyHistoryException.class)
                .hasMessage("OWNER_PRIVATE_HISTORY_DISABLED");
        verifyNoInteractions(instruments, source, isinSource, archive, calendar);
    }

    @Test
    void refusesUnmappedSecurityWithoutCallingUpstoxHistory() {
        when(source.enabled()).thenReturn(true);
        when(instruments.requireActiveInstrument(17)).thenReturn(instrument());
        when(isinSource.resolve("NSE", SYMBOL)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().acquire(OWNER, 17, DAY, DAY))
                .isInstanceOf(OwnerPrivateDailyHistoryService.DailyHistoryException.class)
                .hasMessage("UPSTOX_ISIN_MAPPING_UNAVAILABLE");
        verifyNoInteractions(archive);
    }
}
