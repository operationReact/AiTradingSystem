package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataRepository;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DailySwingScanServiceTest {
    private static final long ID = 42L;
    private static final UUID CATALOGUE = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final Instant SLOT_BASE = Instant.parse("2025-06-02T03:45:00Z"); // 09:15 IST daily slot
    private final ResearchScanRepository scans = mock(ResearchScanRepository.class);
    private final MarketDataRepository marketData = mock(MarketDataRepository.class);

    /** Deterministic calendar: every day trades; session closes at 09:00Z; daily slot is 03:45Z. */
    private final MarketSessionCalendar calendar = new MarketSessionCalendar() {
        @Override public boolean isTradingDay(LocalDate date) { return true; }
        @Override public MarketSession session(LocalDate date) {
            return new MarketSession(date, date.atTime(3, 45).atZone(ZoneOffset.UTC),
                    date.atTime(9, 0).atZone(ZoneOffset.UTC), true);
        }
        @Override public boolean isInsideCashSession(Instant instant) { return false; }
        @Override public Optional<Instant> previousExpectedCandle(Instant c, HistoricalCandleInterval i) { return Optional.empty(); }
        @Override public List<ExpectedCandleSlot> expectedSlots(LocalDate date, HistoricalCandleInterval interval) {
            return List.of(new ExpectedCandleSlot(date.atTime(3, 45).toInstant(ZoneOffset.UTC), interval));
        }
    };

    @Test
    void swingStrategiesFilterExcludesIntradayStrategies() {
        DailySwingScanService service = service(registryWithSwingAndIntraday(), freshClock(201));
        List<String> codes = service.swingStrategies().stream().map(ScannerStrategy::name).toList();
        assertEquals(8, codes.size());
        assertTrue(codes.contains(SwingDonchianBreakoutStrategy.NAME));
        assertTrue(codes.stream().noneMatch(c -> c.equals(VolumeBreakoutStrategy.NAME)));
    }

    @Test
    void freshDailySeriesProducesSwingCandidates() {
        DailySwingScanService service = service(swingRegistry(), freshClock(201));
        stubUniverse();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt())).thenReturn(risingDaily(201, 5000));
        when(scans.saveCandidate(any(UUID.class), any(ScanCandidate.class), any(), any(), any(), any())).thenReturn(true);
        stubRequireRun("SUCCEEDED");

        service.run(100);

        verify(scans, atLeastOnce()).saveOutcome(any(UUID.class), eq(ID), any(), eq(ScannerEngine.CANDIDATE),
                eq(ScannerEngine.CANDIDATE), any());
        verify(scans, atLeastOnce()).saveCandidate(any(UUID.class), any(ScanCandidate.class), any(), any(), eq(CATALOGUE), any());
        verify(scans).finishRun(any(UUID.class), eq(1), anyInt());
    }

    @Test
    void staleDailySeriesIsRecordedAndProducesNoCandidate() {
        // Evaluation 10 days after the last stored bar: the most recent completed session is newer.
        Instant lastBar = SLOT_BASE.plus(Duration.ofDays(200));
        Clock clock = Clock.fixed(lastBar.plus(Duration.ofDays(10)).plus(Duration.ofHours(6)), ZoneOffset.UTC);
        DailySwingScanService service = service(swingRegistry(), clock);
        stubUniverse();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt())).thenReturn(risingDaily(201, 1000));
        stubRequireRun("PARTIAL");

        service.run(100);

        verify(scans, atLeastOnce()).saveOutcome(any(UUID.class), eq(ID), eq(SwingDonchianBreakoutStrategy.NAME),
                eq(ScannerEngine.NOT_EVALUATED), eq("STALE_DATA"), any());
        verify(scans, never()).saveCandidate(any(UUID.class), any(ScanCandidate.class), any(), any(), any(), any());
        verify(scans).partialRun(any(UUID.class), eq(1), eq(0), eq("INCOMPLETE_DAILY_COVERAGE"), any());
    }

    @Test
    void emptyDailyHistoryIsRecordedAsNoCandles() {
        DailySwingScanService service = service(swingRegistry(), freshClock(201));
        stubUniverse();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt())).thenReturn(List.of());
        stubRequireRun("PARTIAL");

        service.run(100);

        verify(scans, atLeastOnce()).saveOutcome(any(UUID.class), eq(ID), eq(SwingDonchianBreakoutStrategy.NAME),
                eq(ScannerEngine.NOT_EVALUATED), eq("NO_CANDLES"), eq(null));
        verify(scans, never()).saveCandidate(any(UUID.class), any(ScanCandidate.class), any(), any(), any(), any());
    }

    @Test
    void insufficientHistoryIsRecordedPerStrategy() {
        DailySwingScanService service = service(swingRegistry(), freshClock(60));
        stubUniverse();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt())).thenReturn(risingDaily(60, 1000));
        stubRequireRun("SUCCEEDED");

        service.run(100);

        // RSI(2) mean reversion needs 201 bars; with only 60 it must be NOT_EVALUATED / INSUFFICIENT_HISTORY.
        verify(scans, atLeastOnce()).saveOutcome(any(UUID.class), eq(ID), eq(SwingRsi2MeanReversionStrategy.NAME),
                eq(ScannerEngine.NOT_EVALUATED), eq("INSUFFICIENT_HISTORY"), any());
    }

    @Test
    void noSwingStrategiesFinishesEmptyRun() {
        StrategyRegistry intradayOnly = new StrategyRegistry(List.of(new VolumeBreakoutStrategy()));
        DailySwingScanService service = service(intradayOnly, freshClock(201));
        stubRequireRun("SUCCEEDED");

        service.run(100);

        verify(scans).saveDiagnostic(any(UUID.class), eq(null), eq(null), eq("WARN"), eq("NO_SWING_STRATEGIES"), any());
        verify(scans).finishRun(any(UUID.class), eq(0), eq(0));
        verify(scans, never()).activeCashEquityUniverse(anyInt());
    }

    // ---- helpers ----
    private DailySwingScanService service(StrategyRegistry registry, Clock clock) {
        return new DailySwingScanService(scans, marketData, null, calendar, clock, registry, null, 3500, true);
    }

    private Clock freshClock(int bars) {
        Instant lastBar = SLOT_BASE.plus(Duration.ofDays(bars - 1L));
        return Clock.fixed(lastBar.plus(Duration.ofHours(6)), ZoneOffset.UTC);
    }

    @Test
    void historyGapBeyondQualityWindowIsAnExplicitRejectionNotAnException() {
        // PAPER run 51db1ab7: ADANIGREEN/NUVAMA/RITES/NSLNISP had 341-531 day gaps, so 253 bars spanned
        // 708-808 days and the quality service threw. The scan must record a per-instrument rejection.
        var quality = mock(in.aitradingsystem.marketdata.MarketDataQualityService.class);
        var configs = mock(StrategyConfigService.class);
        DailySwingScanService service = new DailySwingScanService(scans, marketData, quality, calendar,
                freshClock(201), swingRegistry(), configs, 3500, false);
        stubUniverse();
        List<MarketCandle> gapped = risingDaily(201, 5000).stream().map(c -> c.id() > 50 ? c : new MarketCandle(
                c.id(), c.instrumentId(), c.exchange(), c.tradingSymbol(), c.symbolToken(), c.catalogueVersion(),
                c.interval(), c.candleTime().minus(Duration.ofDays(500)), c.open(), c.high(), c.low(), c.close(),
                c.volume(), c.source(), c.fetchedAt())).toList();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt())).thenReturn(gapped);
        stubRequireRun("SUCCEEDED");

        service.run(100);

        verify(scans, atLeastOnce()).saveOutcome(any(UUID.class), eq(ID), eq(SwingDonchianBreakoutStrategy.NAME),
                eq(ScannerEngine.NOT_EVALUATED), eq("QUALITY_WINDOW_EXCEEDED"), any());
        verify(scans).saveDiagnostic(any(UUID.class), eq(ID), eq(null), eq("WARN"), eq("QUALITY_WINDOW_EXCEEDED"),
                org.mockito.ArgumentMatchers.contains("gap of 501 days"));
        verify(scans, never()).saveDiagnostic(any(UUID.class), any(), any(), eq("ERROR"),
                eq("INSTRUMENT_SCAN_FAILED"), any());
        verify(quality, never()).evaluateBars(anyLong(), any(), any());
        verify(scans, never()).saveCandidate(any(UUID.class), any(ScanCandidate.class), any(), any(), any(), any());
        verify(scans).finishRun(any(UUID.class), eq(1), eq(0));
    }

    @Test
    void largestGapDaysMeasuresTheWidestHole() {
        List<MarketCandle> bars = risingDaily(5, 1000);
        assertEquals(1, DailySwingScanService.largestGapDays(bars));
    }

    private void stubUniverse() {
        Instrument stock = new Instrument(ID, "NSE_CM", "NSE", "42", "RELIANCE-EQ", "Reliance", "EQ",
                null, null, 1, new BigDecimal("0.05"), CATALOGUE);
        when(scans.activeCashEquityUniverse(100)).thenReturn(List.of(stock));
    }

    private void stubRequireRun(String status) {
        when(scans.requireRun(any(UUID.class))).thenReturn(new ResearchScanSummary(
                UUID.randomUUID(), "ONE_DAY", status, 1, 1, 1, "SWING", Instant.now(), Instant.now(), null, null));
    }

    private static StrategyRegistry swingRegistry() {
        return new StrategyRegistry(List.of(
                new SwingDonchianBreakoutStrategy(), new SwingEmaPullbackStrategy(),
                new SwingRsi2MeanReversionStrategy(), new SwingMacdCrossStrategy(),
                new SwingBollingerReversionStrategy(), new SwingNewHighVolumeStrategy(),
                new SwingGoldenRegimePullbackStrategy(), new SwingAtrTrendStrategy()));
    }

    private static StrategyRegistry registryWithSwingAndIntraday() {
        return new StrategyRegistry(List.of(
                new SwingDonchianBreakoutStrategy(), new SwingEmaPullbackStrategy(),
                new SwingRsi2MeanReversionStrategy(), new SwingMacdCrossStrategy(),
                new SwingBollingerReversionStrategy(), new SwingNewHighVolumeStrategy(),
                new SwingGoldenRegimePullbackStrategy(), new SwingAtrTrendStrategy(),
                new VolumeBreakoutStrategy(), new RsiReversalStrategy()));
    }

    /** Rising daily series on exact daily slots; the last bar carries a volume spike. */
    private static List<MarketCandle> risingDaily(int n, long lastVolume) {
        java.util.List<MarketCandle> bars = new java.util.ArrayList<>();
        double close = 100.0;
        for (int i = 0; i < n; i++) {
            double open = i == 0 ? close - 0.6 : bars.get(i - 1).close().doubleValue();
            double high = close * 1.002;
            double low = Math.min(open, close) * 0.998;
            long vol = i == n - 1 ? lastVolume : 1000;
            bars.add(new MarketCandle(i + 1, ID, "NSE", "RELIANCE-EQ", "42", CATALOGUE, "ONE_DAY",
                    SLOT_BASE.plus(Duration.ofDays(i)), bd(open), bd(high), bd(low), bd(close), vol, "TEST_FIXTURE",
                    SLOT_BASE.plus(Duration.ofDays(i))));
            close += 0.6;
        }
        return bars;
    }

    @Test
    void acceptsProviderMidnightForTheMostRecentCompletedSession() {
        DailySwingScanService service = service(swingRegistry(), freshClock(201));
        stubUniverse();
        when(marketData.recentCandles(eq(ID), eq("ONE_DAY"), anyInt()))
                .thenReturn(risingDaily(201, 5000).stream().map(c -> new MarketCandle(
                    c.id(), c.instrumentId(), c.exchange(), c.tradingSymbol(), c.symbolToken(),
                    c.catalogueVersion(), c.interval(), c.candleTime().minus(Duration.ofMinutes(555)),
                    c.open(), c.high(), c.low(), c.close(), c.volume(), c.source(), c.fetchedAt()
                )).toList());
        stubRequireRun("SUCCEEDED");

        service.run(100);

        verify(scans).finishRun(any(UUID.class), eq(1), anyInt());
        verify(scans, never()).partialRun(any(UUID.class), anyInt(), anyInt(), any(), any());
    }

    private static BigDecimal bd(double v) {
        return new BigDecimal(Double.toString(v));
    }
}
