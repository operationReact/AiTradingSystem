package in.aitradingsystem.certification;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import in.aitradingsystem.backtest.BacktestException;
import in.aitradingsystem.backtest.OwnerPrivateCandleDataset;
import in.aitradingsystem.backtest.SmaBacktestEngine;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.mind.MindPaperCycleService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OwnerIntradayResearchPilotTest {
    private static final LocalDate START=LocalDate.of(2026,7,1);
    private static final LocalDate LIMIT=LocalDate.of(2026,10,30);
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final List<LocalDate> DATES=IntStream.range(0,60)
        .mapToObj(i->START.plusDays(i)).toList();
    private static final LocalDate END=DATES.getLast();
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final OwnerPrivateCandleDataset dataset=mock(OwnerPrivateCandleDataset.class);
    private final IntradayStrategyEligibilityRepository eligibility=mock(IntradayStrategyEligibilityRepository.class);
    private final CertificationJobService jobs=mock(CertificationJobService.class);
    private final Clock clock=Clock.fixed(Instant.parse("2026-12-11T00:00:00Z"),ZoneOffset.UTC);
    private final Instrument instrument=new Instrument(42,"NSE_CM","NSE","2885","RELIANCE-EQ",
        "Reliance","EQ",null,null,1,new BigDecimal("0.05"),UUID.randomUUID());

    @BeforeEach void setup() {
        when(dataset.bound()).thenReturn(true);
        when(instruments.activeInstrumentBySymbol("NSE","RELIANCE-EQ")).thenReturn(Optional.of(instrument));
        when(calendar.expectedSessionDates(START,LIMIT,INTERVAL)).thenReturn(DATES);
        var row=mock(IntradayStrategyEligibility.class);
        when(row.intradayInScope()).thenReturn(true);
        when(row.dataReadiness()).thenReturn("READY");
        when(row.certificationStatus()).thenReturn("NOT_CERTIFIED");
        when(row.evaluationStatus()).thenReturn("PENDING");
        when(eligibility.find("strategy.STR-001")).thenReturn(Optional.of(row));
        when(eligibility.find("strategy.STR-024")).thenReturn(Optional.of(row));
        when(eligibility.find("strategy.STR-036")).thenReturn(Optional.of(row));
        when(jobs.findJobByIdempotencyKey(anyString())).thenReturn(Optional.empty());
    }

    private OwnerIntradayResearchPilot pilot(String owner,String mode) {
        return new OwnerIntradayResearchPilot(instruments,calendar,dataset,eligibility,jobs,
            clock,owner,mode,START.toString(),LIMIT.toString());
    }

    @Test void noJobBeforeCompletePrivateWindow() {
        when(dataset.load(instrument,INTERVAL,START,END)).thenThrow(
            new BacktestException("DATA_COVERAGE_INCOMPLETE","Missing candle"));
        pilot("owner","PAPER").tick();
        verify(jobs,never()).createJob(anyString(),anyString(),anyString(),anyString(),anyLong(),any(),any(),anyInt(),anyList());
        verify(jobs,never()).processPending(any());
    }

    @Test void startsOnlyExactMappedOfflineEvaluationsAfterCoverage() {
        var coverage=new OwnerPrivateCandleDataset.Coverage(60,60,4500,4500,0,0,0,List.of(),
            Instant.EPOCH,Instant.EPOCH.plusSeconds(1));
        when(dataset.load(instrument,INTERVAL,START,END)).thenReturn(
            new OwnerPrivateCandleDataset.Loaded(List.of(),coverage));
        UUID id=UUID.randomUUID();
        var refs=List.of(
            new CertificationJobService.StrategyRef("strategy.STR-001",SmaBacktestEngine.STRATEGY_VERSION),
            new CertificationJobService.StrategyRef("strategy.STR-024",MindPaperCycleService.ORB_STRATEGY_CODE),
            new CertificationJobService.StrategyRef("strategy.STR-036",MindPaperCycleService.RSI_REVERSAL_STRATEGY_CODE));
        when(jobs.createJob(anyString(),eq("p00-03.v1"),eq("OWNER_PRIVATE_BROKER"),eq("FIVE_MINUTE"),
            eq(42L),eq(START),eq(END),eq(1),eq(refs))).thenReturn(id);
        pilot("owner","PAPER").tick();
        verify(jobs).createJob(startsWith("owner-research-pilot-v1:"),eq("p00-03.v1"),
            eq("OWNER_PRIVATE_BROKER"),eq("FIVE_MINUTE"),eq(42L),eq(START),eq(END),eq(1),eq(refs));
        verify(jobs).processPending(id);
        verify(jobs).findJobByIdempotencyKey(startsWith("owner-research-pilot-v1:"));
        verifyNoMoreInteractions(jobs);
    }

    @Test void resumesExistingJobWithoutCreatingAnother() {
        UUID id=UUID.randomUUID();
        when(jobs.findJobByIdempotencyKey(anyString())).thenReturn(Optional.of(id));
        pilot("owner","PAPER").tick();
        verify(jobs).processPending(id);
        verify(jobs,never()).createJob(anyString(),anyString(),anyString(),anyString(),anyLong(),any(),any(),anyInt(),anyList());
        verify(dataset,never()).load(any(),any(),any(),any());
    }

    @Test void rejectsLiveAndMissingOwner() {
        pilot("owner","LIVE").tick();
        pilot("","PAPER").tick();
        verifyNoInteractions(jobs,instruments,calendar);
    }

    @Test void insufficientCalendarDoesNotEvenReadDataset() {
        when(calendar.expectedSessionDates(START,LIMIT,INTERVAL)).thenReturn(DATES.subList(0,59));
        pilot("owner","PAPER").tick();
        verifyNoInteractions(jobs);
        verify(dataset,never()).load(any(),any(),any(),any());
    }
}
