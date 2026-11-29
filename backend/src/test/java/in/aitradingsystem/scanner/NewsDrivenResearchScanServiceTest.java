package in.aitradingsystem.scanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataQualityResult;
import in.aitradingsystem.marketdata.MarketDataQualityService;
import in.aitradingsystem.marketdata.MarketDataRepository;
import in.aitradingsystem.news.feature.NewsContext;
import in.aitradingsystem.news.feature.NewsFeatureService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class NewsDrivenResearchScanServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T05:00:00Z");
    private static final UUID CATALOGUE = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID RUN_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final long INSTRUMENT_ID = 42L;
    private static final String SYMBOL = "RELIANCE-EQ";

    private ResearchScanRepository scans;
    private MarketDataRepository marketData;
    private MarketDataQualityService quality;
    private NewsFeatureService news;
    private NewsDrivenResearchScanService service;

    @BeforeEach
    void setUp() {
        scans = mock(ResearchScanRepository.class);
        marketData = mock(MarketDataRepository.class);
        quality = mock(MarketDataQualityService.class);
        news = mock(NewsFeatureService.class);
        service = new NewsDrivenResearchScanService(
            scans, marketData, quality, news, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void positiveEligibleNews_persistsResearchOnlyCandidateAndAsOfEvidence() {
        Instrument instrument = instrument();
        List<MarketCandle> bars = candles(64);
        Instant cutoff = bars.getLast().candleTime();
        NewsContext context = context(new BigDecimal("0.75"), "POSITIVE", "LOW", false);

        when(news.enabled()).thenReturn(true);
        when(scans.activeCashEquityUniverse(100)).thenReturn(List.of(instrument));
        when(marketData.recentCandles(INSTRUMENT_ID, "FIVE_MINUTE", 64)).thenReturn(bars);
        when(quality.eligibleForResearch(org.mockito.ArgumentMatchers.<MarketDataQualityResult>any()))
            .thenReturn(true);
        when(news.contextFor(INSTRUMENT_ID, SYMBOL, NOW)).thenReturn(context);
        when(news.toJson(context)).thenReturn("{\"includedCount\":1}");
        when(scans.saveCandidate(any(UUID.class), any(ScanCandidate.class), eq("1.0.0"),
            isNull(), eq(CATALOGUE), eq(cutoff))).thenReturn(true);
        when(scans.requireRun(any(UUID.class))).thenReturn(summary("COMPLETED", 1, 1, null));

        ResearchScanSummary result = service.run(HistoricalCandleInterval.FIVE_MINUTE, 100);

        assertThat(result.status()).isEqualTo("COMPLETED");
        assertThat(result.scannedCount()).isEqualTo(1);
        assertThat(result.candidateCount()).isEqualTo(1);
        verify(scans).createRun(any(UUID.class), eq("FIVE_MINUTE"), eq(100),
            eq(NewsDrivenResearchScanService.STRATEGY));
        verify(scans).saveOutcome(any(UUID.class), eq(INSTRUMENT_ID),
            eq(NewsDrivenResearchScanService.STRATEGY), eq("CANDIDATE"),
            eq("NEWS_DIRECTIONAL_EVIDENCE"), eq(cutoff));
        var candidate = org.mockito.ArgumentCaptor.forClass(ScanCandidate.class);
        verify(scans).saveCandidate(any(UUID.class), candidate.capture(), eq("1.0.0"),
            isNull(), eq(CATALOGUE), eq(cutoff));
        assertThat(candidate.getValue().strategy()).isEqualTo(NewsDrivenResearchScanService.STRATEGY);
        assertThat(candidate.getValue().score()).isEqualTo(0.75);
        assertThat(candidate.getValue().reasons())
            .contains("NEWS_ORIGINATED", "NEWS_DIRECTION_POSITIVE", "NEWS_EVIDENCE_COUNT_1");
        verify(scans).recordNewsContext(any(UUID.class), eq(INSTRUMENT_ID),
            eq(NewsDrivenResearchScanService.STRATEGY), eq(cutoff), eq("{\"includedCount\":1}"));
        verify(scans).finishRun(any(UUID.class), eq(1), eq(1));
    }

    @Test
    void insufficientCandleHistory_isRecordedAsPartialAndNeverEvaluatesNews() {
        Instrument instrument = instrument();
        List<MarketCandle> bars = candles(8);
        Instant lastAvailable = bars.getLast().candleTime();

        when(news.enabled()).thenReturn(true);
        when(scans.activeCashEquityUniverse(100)).thenReturn(List.of(instrument));
        when(marketData.recentCandles(INSTRUMENT_ID, "FIVE_MINUTE", 64)).thenReturn(bars);
        when(scans.requireRun(any(UUID.class))).thenReturn(summary(
            "PARTIAL", 1, 0, "INCOMPLETE_HISTORY_COVERAGE"));

        ResearchScanSummary result = service.run(HistoricalCandleInterval.FIVE_MINUTE, 100);

        assertThat(result.status()).isEqualTo("PARTIAL");
        verify(scans).saveDiagnostic(any(UUID.class), eq(INSTRUMENT_ID),
            eq(NewsDrivenResearchScanService.STRATEGY), eq("WARN"),
            eq("INSUFFICIENT_CANDLE_HISTORY"), anyString());
        verify(scans).saveOutcome(any(UUID.class), eq(INSTRUMENT_ID),
            eq(NewsDrivenResearchScanService.STRATEGY), eq("NOT_EVALUATED"),
            eq("INSUFFICIENT_CANDLE_HISTORY"), eq(lastAvailable));
        verify(scans).partialRun(any(UUID.class), eq(1), eq(0),
            eq("INCOMPLETE_HISTORY_COVERAGE"), anyString());
        verify(news, never()).contextFor(anyLong(), anyString(), any(Instant.class));
        verifyNoInteractions(quality);
    }

    @Test
    void disabledNewsContext_failsClosedBeforeCreatingRun() {
        when(news.enabled()).thenReturn(false);

        assertThatThrownBy(() -> service.run(HistoricalCandleInterval.FIVE_MINUTE, 100))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode().value())
                .isEqualTo(409));

        verifyNoInteractions(scans, marketData, quality);
        verify(news, never()).contextFor(anyLong(), anyString(), any(Instant.class));
    }

    @Test
    void lowDirectionStrength_recordsNoSignalAndDoesNotPersistCandidate() {
        Instrument instrument = instrument();
        List<MarketCandle> bars = candles(64);
        Instant cutoff = bars.getLast().candleTime();
        NewsContext context = context(new BigDecimal("0.49"), "POSITIVE", "LOW", false);

        when(news.enabled()).thenReturn(true);
        when(scans.activeCashEquityUniverse(100)).thenReturn(List.of(instrument));
        when(marketData.recentCandles(INSTRUMENT_ID, "FIVE_MINUTE", 64)).thenReturn(bars);
        when(quality.eligibleForResearch(org.mockito.ArgumentMatchers.<MarketDataQualityResult>any()))
            .thenReturn(true);
        when(news.contextFor(INSTRUMENT_ID, SYMBOL, NOW)).thenReturn(context);
        when(scans.requireRun(any(UUID.class))).thenReturn(summary("COMPLETED", 1, 0, null));

        service.run(HistoricalCandleInterval.FIVE_MINUTE, 100);

        verify(scans).saveOutcome(any(UUID.class), eq(INSTRUMENT_ID),
            eq(NewsDrivenResearchScanService.STRATEGY), eq("NO_SIGNAL"),
            eq("NEWS_DIRECTION_BELOW_THRESHOLD"), eq(cutoff));
        verify(scans, never()).saveCandidate(any(), any(), anyString(), any(), any(), any());
        verify(scans).finishRun(any(UUID.class), eq(1), eq(0));
    }

    private static Instrument instrument() {
        return new Instrument(INSTRUMENT_ID, "NSE_CM", "NSE", "2885", SYMBOL, "Reliance Industries",
            "EQ", null, null, 1, new BigDecimal("0.05"), CATALOGUE);
    }

    private static List<MarketCandle> candles(int count) {
        Instant cutoff = NOW.minusSeconds(300);
        Instant first = cutoff.minusSeconds((long) (count - 1) * 300);
        return java.util.stream.IntStream.range(0, count)
            .mapToObj(index -> {
                Instant time = first.plusSeconds((long) index * 300);
                return new MarketCandle(index + 1L, INSTRUMENT_ID, "NSE", SYMBOL, "2885", CATALOGUE,
                    "FIVE_MINUTE", time, new BigDecimal("99"), new BigDecimal("101"),
                    new BigDecimal("98"), new BigDecimal("100"), 1000L, "TEST", NOW);
            }).toList();
    }

    private static NewsContext context(BigDecimal direction, String side, String uncertainty, boolean blackout) {
        return new NewsContext("news-context.v1", INSTRUMENT_ID, SYMBOL, NOW,
            NewsContext.STATUS_INCLUDED_EVIDENCE, direction, side, uncertainty, 1, 0,
            List.of(), List.of(), blackout, "NOT_LISTED", null);
    }

    private static ResearchScanSummary summary(String status, int scanned, int candidates, String errorCode) {
        return new ResearchScanSummary(RUN_ID, "FIVE_MINUTE", status, 100, scanned, candidates,
            NewsDrivenResearchScanService.STRATEGY, NOW, NOW, errorCode, null);
    }
}
