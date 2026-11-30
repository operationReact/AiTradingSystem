package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class WalkForwardCertificationBindingTest {
    private static final String CODE="OPENING_RANGE_BREAKOUT_V1", VERSION="v1";
    private static final String DATASET=OwnerPrivateCandleDataset.DATASET_OWNER_PRIVATE;
    private static final LocalDate FROM=LocalDate.of(2026,9,1);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final PaperBacktestService backtests=mock(PaperBacktestService.class);
    private final WalkForwardRepository repository=mock(WalkForwardRepository.class);
    private final WalkForwardValidationService service=new WalkForwardValidationService(
        instruments,backtests,repository,Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"),ZoneOffset.UTC));

    private WalkForwardRequest request() {
        Instrument instrument=mock(Instrument.class);
        when(instrument.id()).thenReturn(1L);
        when(instrument.exchange()).thenReturn("NSE");
        when(instrument.tradingSymbol()).thenReturn("RELIANCE");
        when(instruments.requireActiveInstrument(1L)).thenReturn(instrument);
        return new WalkForwardRequest(1L,HistoricalCandleInterval.FIVE_MINUTE,FROM,FROM.plusDays(2),
            2,1,1,new BigDecimal("100000"));
    }

    private void mockBacktests(String recordedCode,String recordedSource,String recordedVersion) {
        when(backtests.run(any(PaperBacktestRequest.class))).thenAnswer(invocation->{
            PaperBacktestRequest input=invocation.getArgument(0);
            UUID id=UUID.randomUUID();
            var summary=mock(BacktestRunSummary.class);
            when(summary.id()).thenReturn(id);
            when(summary.instrumentId()).thenReturn(input.instrumentId());
            when(summary.interval()).thenReturn(input.interval().name());
            when(summary.fromDate()).thenReturn(input.fromDate());
            when(summary.toDate()).thenReturn(input.toDate());
            when(summary.candlesEvaluated()).thenReturn(75);
            when(summary.strategyVersion()).thenReturn(VERSION);
            when(summary.totalReturnPercent()).thenReturn(BigDecimal.ZERO);
            when(summary.maxDrawdownPercent()).thenReturn(BigDecimal.ZERO);
            var evidence=new BacktestRepository.RunEvidence(id,recordedCode,recordedVersion,
                "STRATEGY_BACKTEST_ENGINE",input.interval().name(),input.fromDate(),input.toDate(),
                recordedSource,"15:15","NOT_CERTIFIED","[]","{}",0,BigDecimal.ZERO,BigDecimal.ZERO,
                BigDecimal.ZERO,null);
            when(backtests.evidence(id)).thenReturn(Optional.of(evidence));
            return new PaperBacktestDetail(summary,List.of());
        });
    }

    @Test void bothFoldsUseIdenticalStrategyVersionAndOwnerDataset() {
        var req=request();
        mockBacktests(CODE,OwnerPrivateCandleDataset.SOURCE_OWNER_PRIVATE,VERSION);
        service.runForCertification(req,CODE,DATASET,VERSION);
        var requests=ArgumentCaptor.forClass(PaperBacktestRequest.class);
        verify(backtests,times(2)).run(requests.capture());
        assertThat(requests.getAllValues()).allSatisfy(r->{
            assertThat(r.strategyCode()).isEqualTo(CODE);
            assertThat(r.dataset()).isEqualTo(DATASET);
        });
        assertThat(requests.getAllValues().get(0).toDate())
            .isBefore(requests.getAllValues().get(1).fromDate());
        var run=ArgumentCaptor.forClass(BacktestWalkForwardRun.class);
        verify(repository).create(run.capture());
        assertThat(run.getValue().strategyCode()).isEqualTo(CODE);
        assertThat(run.getValue().strategyVersion()).isEqualTo(VERSION);
        verify(repository).saveFold(any(BacktestWalkForwardFold.class));
        verify(repository).complete(eq(run.getValue().id()),any(Instant.class));
    }

    @Test void sharedDataCannotSubstituteForOwnerDataset() {
        var req=request();
        mockBacktests(CODE,"MARKET_CANDLE",VERSION);
        assertThatThrownBy(()->service.runForCertification(req,CODE,DATASET,VERSION))
            .isInstanceOf(BacktestException.class).satisfies(e->
                assertThat(((BacktestException)e).code()).isEqualTo("OOS_EVIDENCE_MISMATCH"));
        verify(repository,never()).saveFold(any());
        verify(repository,never()).complete(any(),any());
        verify(repository).fail(any(),any(),anyString());
    }

    @Test void differentStrategyOrVersionCannotSupplyCertificationEvidence() {
        var req=request();
        mockBacktests("SMA_TREND_VOLUME_V1",OwnerPrivateCandleDataset.SOURCE_OWNER_PRIVATE,VERSION);
        assertThatThrownBy(()->service.runForCertification(req,CODE,DATASET,VERSION))
            .isInstanceOf(BacktestException.class);
        verify(repository,never()).complete(any(),any());
    }
}
