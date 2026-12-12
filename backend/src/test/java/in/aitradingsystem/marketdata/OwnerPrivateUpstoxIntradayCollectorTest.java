package in.aitradingsystem.marketdata;

import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OwnerPrivateUpstoxIntradayCollectorTest {
    private static final String OWNER="owner-test", ISIN="INE002A01018", KEY="NSE_EQ|"+ISIN;
    private static final LocalDate FIRST=LocalDate.of(2026,7,1), SECOND=FIRST.plusDays(1);
    private static final Instant NOW=Instant.parse("2026-12-12T20:00:00Z");
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final BigDecimal PRICE=BigDecimal.valueOf(100);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final UpstoxAnalyticsSource source=mock(UpstoxAnalyticsSource.class);
    private final UpstoxNseEquityIsinSource identities=mock(UpstoxNseEquityIsinSource.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final OwnerPrivateUpstoxIntradayArchive archive=mock(OwnerPrivateUpstoxIntradayArchive.class);
    private final Instrument instrument=new Instrument(1,"NSE_CM","NSE","2885","RELIANCE-EQ",
            "Reliance","EQ",null,null,1,BigDecimal.valueOf(.05),UUID.randomUUID());
    private final OwnerPrivateUpstoxIntradayCollector collector=new OwnerPrivateUpstoxIntradayCollector(
            instruments,source,identities,calendar,archive,Clock.fixed(NOW,ZoneOffset.UTC),
            OWNER,"PAPER",FIRST.toString(),SECOND.toString());

    @BeforeEach void setup(){
        when(source.enabled()).thenReturn(true);
        when(instruments.activeInstrumentBySymbol("NSE","RELIANCE-EQ")).thenReturn(Optional.of(instrument));
        when(identities.resolve("NSE","RELIANCE-EQ")).thenReturn(Optional.of(ISIN));
        when(calendar.expectedSessionDates(FIRST,SECOND,INTERVAL)).thenReturn(List.of(FIRST,SECOND));
        for(var day:List.of(FIRST,SECOND)){
            var open=day.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
            when(calendar.expectedSlots(day,INTERVAL)).thenReturn(IntStream.range(0,75)
                    .mapToObj(j->new ExpectedCandleSlot(open.plusSeconds(j*300L),INTERVAL)).toList());
            when(source.historicalEquityCandles(KEY,"minutes",5,day,day)).thenReturn(
                    IntStream.range(0,75).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                            open.plusSeconds(j*300L),PRICE,PRICE,PRICE,PRICE,100,0)).toList());
        }
        when(archive.attemptedDates(OWNER,ISIN,FIRST,SECOND,NOW)).thenReturn(List.of(),List.of(FIRST));
        when(archive.claim(OWNER,ISIN,FIRST,NOW)).thenReturn(true,false);
        when(archive.claim(OWNER,ISIN,SECOND,NOW)).thenReturn(true);
    }

    @Test void incompleteSessionDoesNotBlockNextSession(){
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST)).thenReturn(List.of());
        collector.collectOne();
        collector.collectOne();
        verify(archive).fail(OWNER,ISIN,FIRST,NOW);
        verify(source,times(2)).historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST);
        verify(archive,never()).save(eq(OWNER),eq(ISIN),eq(FIRST),eq(NOW),any());
        verify(archive).save(eq(OWNER),eq(ISIN),eq(SECOND),eq(NOW),any());
    }

    @Test void malformedProviderCandlesDoNotBlockNextSession(){
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST))
                .thenThrow(new IllegalStateException("UPSTOX_INVALID_CANDLES"));
        collector.collectOne();
        collector.collectOne();
        verify(archive).fail(OWNER,ISIN,FIRST,NOW);
        verify(archive).save(eq(OWNER),eq(ISIN),eq(SECOND),eq(NOW),any());
    }

    @Test void transientInvalidSessionRecoversImmediately(){
        var open=FIRST.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
        var valid=IntStream.range(0,75).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                open.plusSeconds(j*300L),PRICE,PRICE,PRICE,PRICE,100,0)).toList();
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST))
                .thenReturn(List.of(),valid);
        collector.collectOne();
        verify(source,times(2)).historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST);
        verify(archive).save(eq(OWNER),eq(ISIN),eq(FIRST),eq(NOW),any());
        verify(archive,never()).fail(OWNER,ISIN,FIRST,NOW);
    }

    @Test void twiceRejectedNativeSessionRecoversFromCompleteMinuteBars(){
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST)).thenReturn(List.of());
        var open=FIRST.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
        when(source.historicalEquityCandles(KEY,"minutes",1,FIRST,FIRST)).thenReturn(
                IntStream.range(0,375).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                    open.plusSeconds(j*60L),PRICE,PRICE,PRICE,PRICE,100,0)).toList());
        collector.collectOne();
        verify(source,times(2)).historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST);
        verify(source).historicalEquityCandles(KEY,"minutes",1,FIRST,FIRST);
        verify(archive).save(eq(OWNER),eq(ISIN),eq(FIRST),eq(NOW),
                argThat(s->s.sourceIntervalMinutes()==1&&s.candles().size()==75));
        verify(archive,never()).fail(OWNER,ISIN,FIRST,NOW);
    }
    @Test void untouchedSessionsPrecedeFailuresAndOldAttemptsRotate(){
        var third=SECOND.plusDays(1);
        assertThat(OwnerPrivateUpstoxIntradayCollector.orderedDates(
                List.of(FIRST,SECOND,third),List.of(SECOND,FIRST)))
                .containsExactly(third,SECOND,FIRST);
    }

    @Test void rateLimitRetainsGlobalBackoff(){
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST))
                .thenThrow(new IllegalStateException("UPSTOX_RATE_LIMITED"));
        collector.collectOne();
        collector.collectOne();
        verify(archive).fail(OWNER,ISIN,FIRST,NOW);
        verify(archive,never()).claim(OWNER,ISIN,SECOND,NOW);
        verify(source,never()).historicalEquityCandles(KEY,"minutes",5,SECOND,SECOND);
        verify(source,never()).historicalEquityCandles(KEY,"minutes",1,FIRST,FIRST);
    }

    @Test void providerUnavailableRetainsGlobalBackoff(){
        when(source.historicalEquityCandles(KEY,"minutes",5,FIRST,FIRST))
                .thenThrow(new IllegalStateException("UPSTOX_READ_UNAVAILABLE"));
        collector.collectOne();
        collector.collectOne();
        verify(archive).fail(OWNER,ISIN,FIRST,NOW);
        verify(archive,never()).claim(OWNER,ISIN,SECOND,NOW);
    }
}
