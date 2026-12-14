package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.*;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.DayOfWeek;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntradayResearchBatchBacktestServiceTest {
    private static final LocalDate FROM=LocalDate.of(2026,1,1), TO=LocalDate.of(2026,6,30);
    private static final Instant NOW=Instant.parse("2026-12-12T09:00:00Z");
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final MarketDataRepository data=mock(MarketDataRepository.class);
    private final MarketDataQualityService quality=mock(MarketDataQualityService.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final IntradayResearchBatchBacktestService service=new IntradayResearchBatchBacktestService(
            instruments,data,quality,calendar,Clock.fixed(NOW,ZoneOffset.UTC));
    private final Instrument equity=new Instrument(1L,"NSE_CM","NSE","2885","RELIANCE-EQ","Reliance","EQ",
            null,null,1,new BigDecimal(".05"),UUID.fromString("12345678-1234-1234-1234-123456789abc"));
    private static final BigDecimal ZERO=BigDecimal.ZERO;
    private IntradayResearchBatchBacktestService.Request request(int dev){
        return new IntradayResearchBatchBacktestService.Request(1L,FROM,TO,dev,ZERO,ZERO);
    }
    private List<LocalDate> dates(){
        return FROM.datesUntil(TO.plusDays(1)).filter(d->d.getDayOfWeek()!=DayOfWeek.SATURDAY
                &&d.getDayOfWeek()!=DayOfWeek.SUNDAY).toList();
    }
    @Test void unfinishedOrOverlongRequestsNeverReadData(){
        var today=LocalDate.of(2026,12,12);
        assertEquals(IntradayResearchBatchBacktestService.Status.INVALID_REQUEST,service.run(
                new IntradayResearchBatchBacktestService.Request(1L,FROM,today,60,ZERO,ZERO)).status());
        assertEquals(IntradayResearchBatchBacktestService.Status.INVALID_REQUEST,service.run(
                new IntradayResearchBatchBacktestService.Request(1L,FROM,FROM.plusDays(366),60,ZERO,ZERO)).status());
        assertEquals(IntradayResearchBatchBacktestService.Status.INVALID_REQUEST,service.run(
                new IntradayResearchBatchBacktestService.Request(1L,FROM,TO,60,new BigDecimal("-1"),ZERO)).status());
        verifyNoInteractions(instruments,data,quality,calendar);
    }
    @Test void incompleteChronologicalSplitRejectsBeforeCandleLookup(){
        when(instruments.requireActiveInstrument(1L)).thenReturn(equity);
        when(calendar.expectedSessionDates(FROM,TO,HistoricalCandleInterval.FIVE_MINUTE)).thenReturn(dates());
        assertEquals(IntradayResearchBatchBacktestService.Status.INVALID_SPLIT,service.run(request(59)).status());
        assertEquals(IntradayResearchBatchBacktestService.Status.INVALID_SPLIT,service.run(request(dates().size()-19)).status());
        verifyNoInteractions(data,quality);
    }
    @Test void qualityGateCannotBeBypassedForMissingCandles(){
        when(instruments.requireActiveInstrument(1L)).thenReturn(equity);
        when(calendar.expectedSessionDates(FROM,TO,HistoricalCandleInterval.FIVE_MINUTE)).thenReturn(dates());
        var interval=HistoricalCandleInterval.FIVE_MINUTE;
        int expected=dates().size()*75;
        var q=new MarketDataQualityResult(1L,interval,NOW.minusSeconds(600),NOW,expected,expected-1,1,0,0,"HEALTHY",List.of());
        when(quality.evaluate(eq(1L),eq(interval),any(),any())).thenReturn(q);
        when(quality.eligibleForResearch(q)).thenReturn(true);
        var result=service.run(request(60));
        assertEquals(IntradayResearchBatchBacktestService.Status.INCOMPLETE_DATA,result.status());
        assertTrue(result.evaluations().isEmpty());
        verifyNoInteractions(data);
    }
    @Test void qualitySuccessIsNotEnoughWhenRetrievedSnapshotIsIncomplete(){
        when(instruments.requireActiveInstrument(1L)).thenReturn(equity);
        when(calendar.expectedSessionDates(FROM,TO,HistoricalCandleInterval.FIVE_MINUTE)).thenReturn(dates());
        int expected=dates().size()*75;
        var interval=HistoricalCandleInterval.FIVE_MINUTE;
        var q=new MarketDataQualityResult(1L,interval,NOW.minusSeconds(600),NOW,expected,expected,0,0,0,"HEALTHY",List.of());
        when(quality.evaluate(eq(1L),eq(interval),any(),any())).thenReturn(q);
        when(quality.eligibleForResearch(q)).thenReturn(true);
        when(data.backtestCandles(eq(1L),eq(interval.name()),any(),any(),eq(expected+1))).thenReturn(List.of());
        assertEquals(IntradayResearchBatchBacktestService.Status.INCOMPLETE_DATA,service.run(request(60)).status());
    }
    @Test void nonCashInstrumentNeverReachesMarketData(){
        var fno=new Instrument(1L,"NSE_FO","NSE","2885","RELIANCE-FUT","Reliance","FUT",
                TO,null,1,new BigDecimal(".05"),equity.catalogueVersion());
        when(instruments.requireActiveInstrument(1L)).thenReturn(fno);
        assertEquals(IntradayResearchBatchBacktestService.Status.UNSUPPORTED_INSTRUMENT,service.run(request(60)).status());
        verifyNoInteractions(data,quality,calendar);
    }
    @Test void metricsAccountForNetCostsAndRealizedDrawdown(){
        var trades=List.of(trade("11","1","10"),trade("-3","1","-4"),trade("-2","1","-3"),trade("1","1","0"));
        var result=new Result(Status.COMPLETE,80,4,0,trades,new BigDecimal("7"),new BigDecimal("4"),new BigDecimal("3"));
        var m=IntradayResearchBatchBacktestService.metrics(result);
        assertEquals(4,m.trades());assertEquals(1,m.wins());assertEquals(2,m.losses());assertEquals(1,m.flat());
        assertEquals(0,m.winRatePercent().compareTo(new BigDecimal("25")));
        assertEquals(0,m.maxRealizedDrawdownPerShare().compareTo(new BigDecimal("7")));
        assertEquals(0,m.netPnlPerShare().compareTo(new BigDecimal("3")));
        assertEquals(0,m.profitFactor().orElseThrow().compareTo(new BigDecimal("10").divide(new BigDecimal("7"),java.math.MathContext.DECIMAL128)));
    }
    @Test void noLossDoesNotInventAnInfiniteProfitFactor(){
        var m=IntradayResearchBatchBacktestService.metrics(new Result(Status.COMPLETE,80,0,0,List.of(),ZERO,ZERO,ZERO));
        assertTrue(m.profitFactor().isEmpty());assertEquals(0,m.trades());assertEquals(ZERO,m.winRatePercent());
        assertThrows(IllegalArgumentException.class,()->IntradayResearchBatchBacktestService.metrics(
                new Result(Status.INVALID_SESSION,0,0,0,List.of(),ZERO,ZERO,ZERO)));
    }
    @Test void refusesTradeWithInconsistentNetOrNegativeFees(){
        for(var broken:List.of(trade("5","1","5"),trade("5","-1","6"))){
            var r=new Result(Status.COMPLETE,80,1,0,List.of(broken),broken.grossPnl(),broken.fees(),broken.netPnl());
            assertThrows(IllegalArgumentException.class,()->IntradayResearchBatchBacktestService.metrics(r));
        }
    }
    @Test void refusesAggregateThatDoesNotReconcileToTrades(){
        var trades=List.of(trade("5","1","4"));
        for(var broken:List.of(
                new Result(Status.COMPLETE,80,1,0,trades,new BigDecimal("6"),new BigDecimal("2"),new BigDecimal("4")),
                new Result(Status.COMPLETE,80,1,0,trades,new BigDecimal("5"),BigDecimal.ONE,new BigDecimal("3")),
                new Result(Status.COMPLETE,80,2,0,trades,new BigDecimal("5"),BigDecimal.ONE,new BigDecimal("4")))){
            assertThrows(IllegalArgumentException.class,()->IntradayResearchBatchBacktestService.metrics(broken));
        }
    }
    @Test void reconcilesSkippedSignalsAndLossCausedByFees(){
        var m=IntradayResearchBatchBacktestService.metrics(new Result(Status.COMPLETE,80,3,2,
                List.of(trade("0.5","1","-0.5")),new BigDecimal("0.5"),BigDecimal.ONE,new BigDecimal("-0.5")));
        assertEquals(1,m.trades());assertEquals(1,m.losses());
        assertEquals(0,new BigDecimal("0.5").compareTo(m.maxRealizedDrawdownPerShare()));
        assertEquals(0,m.profitFactor().orElseThrow().signum());
    }
    private static Trade trade(String gross,String fees,String net){
        return new Trade(FROM,NOW,NOW,NOW,Direction.LONG,BigDecimal.TEN,BigDecimal.TEN,
                BigDecimal.ONE,new BigDecimal("20"),ExitReason.SESSION_CLOSE,
                new BigDecimal(gross),new BigDecimal(fees),new BigDecimal(net));
    }
}
