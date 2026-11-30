package in.aitradingsystem.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import in.aitradingsystem.certification.ExecutionContext;
import in.aitradingsystem.certification.ExecutionEligibilityGuard;
import in.aitradingsystem.certification.ExecutionEligibilityRules;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A signal's status must reflect the execution-boundary decision for automated PAPER, not a hard-coded label.
 * Only certified strategies may be reported as executable; an uncertified or unguarded strategy stays a candidate.
 */
class StrategySignalStatusTest {
    private static final String STRATEGY = "SMA_TREND_VOLUME_V1";
    private static final long INSTRUMENT_ID = 23L;
    private static final String INTERVAL = HistoricalCandleInterval.FIVE_MINUTE.name();
    private final InstrumentMasterService instruments = mock(InstrumentMasterService.class);
    private final MarketDataRepository marketData = mock(MarketDataRepository.class);
    private final StrategySignalRepository signals = mock(StrategySignalRepository.class);
    private final ExecutionEligibilityGuard guard = mock(ExecutionEligibilityGuard.class);
    private final Instant now = Instant.parse("2026-10-27T08:00:00Z");
    private final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    private final Instrument instrument = new Instrument(INSTRUMENT_ID, "NSE_EQ", "NSE", "token-23",
            "STATUS-EQ", "Status fixture", "EQ", null, null, 1, new BigDecimal("0.05"), UUID.randomUUID());

    @Test
    void certifiedStrategyProducesAnExecutableAutomatedPaperSignal() {
        when(guard.check(ExecutionContext.AUTOMATED_PAPER, STRATEGY))
                .thenReturn(new ExecutionEligibilityRules.Decision(true, "CERTIFIED", false));
        var result = evaluateRisingTrend();

        assertThat(result.signal()).isNotNull();
        assertThat(result.signal().action()).isEqualTo("BUY");
        assertThat(result.signal().status()).isEqualTo("EXECUTABLE_AUTOMATED_PAPER");
        verify(guard).check(ExecutionContext.AUTOMATED_PAPER, STRATEGY);
        verify(signals).save(any(), anyString());
    }

    @Test
    void uncertifiedStrategyStaysANonExecutableCandidate() {
        when(guard.check(ExecutionContext.AUTOMATED_PAPER, STRATEGY))
                .thenReturn(new ExecutionEligibilityRules.Decision(false, "NOT_CERTIFIED", false));
        var result = evaluateRisingTrend();

        assertThat(result.signal().action()).isEqualTo("BUY");
        assertThat(result.signal().status()).isEqualTo("CANDIDATE_NOT_EXECUTABLE");
    }

    @Test
    void withoutAnExecutionGuardTheStatusFailsClosedToCandidate() {
        var service = new StrategyService(instruments, marketData, signals, clock, 5, 20,
                new BigDecimal("2"), new BigDecimal("0.5"), 1440);
        assertThat(service.signalStatus()).isEqualTo("CANDIDATE_NOT_EXECUTABLE");
    }

    @Test
    void statusIsDerivedFromTheGuardForTheAutomatedPaperContextOnly() {
        when(guard.check(ExecutionContext.AUTOMATED_PAPER, STRATEGY))
                .thenReturn(new ExecutionEligibilityRules.Decision(true, "CERTIFIED", false));
        var service = guardedService();
        assertThat(service.signalStatus()).isEqualTo("EXECUTABLE_AUTOMATED_PAPER");
        // Being executable for automated PAPER never implies broker dispatch.
        verify(guard).check(ExecutionContext.AUTOMATED_PAPER, STRATEGY);
    }

    private StrategyEvaluation evaluateRisingTrend() {
        List<MarketCandle> bars = risingBars(now.minusSeconds(30));
        when(instruments.requireActiveInstrument(INSTRUMENT_ID)).thenReturn(instrument);
        when(marketData.countCandles(INSTRUMENT_ID, INTERVAL)).thenReturn(bars.size());
        when(marketData.recentCandles(INSTRUMENT_ID, INTERVAL, 21)).thenReturn(bars);
        return guardedService().evaluate(INSTRUMENT_ID, HistoricalCandleInterval.FIVE_MINUTE);
    }

    private StrategyService guardedService() {
        return new StrategyService(instruments, marketData, signals, clock, 5, 20,
                new BigDecimal("2"), new BigDecimal("0.5"), 1440, guard);
    }

    private List<MarketCandle> risingBars(Instant latest) {
        UUID catalogue = instrument.catalogueVersion();
        ArrayList<MarketCandle> bars = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            BigDecimal close = BigDecimal.valueOf(100 + i);
            Instant time = latest.minusSeconds(60L * (20 - i));
            long volume = i == 20 ? 3_000L : 1_000L;
            bars.add(new MarketCandle(i + 1L, INSTRUMENT_ID, "NSE", "STATUS-EQ", "token-23", catalogue,
                    INTERVAL, time, close, close.add(BigDecimal.ONE), close.subtract(BigDecimal.ONE),
                    close, volume, "TEST_FIXTURE", time));
        }
        return List.copyOf(bars);
    }
}
