package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OwnerPrivateUpstoxIntradaySessionReaderTest {
    private static final LocalDate DAY=LocalDate.of(2026,7,1);
    private static final Instant OPEN=DAY.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
    private static final String ISIN="INE002A01018";
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final BigDecimal PRICE=BigDecimal.valueOf(100);
    private final UpstoxAnalyticsSource source=mock(UpstoxAnalyticsSource.class);
    private final UpstoxNseEquityIsinSource identities=mock(UpstoxNseEquityIsinSource.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final Instrument instrument=new Instrument(1,"NSE_CM","NSE","2885","RELIANCE-EQ",
            "Reliance","EQ",null,null,1,BigDecimal.valueOf(.05),UUID.randomUUID());
    private final OwnerPrivateUpstoxIntradaySessionReader reader=new OwnerPrivateUpstoxIntradaySessionReader(
            source,identities,calendar,Clock.fixed(OPEN.plusSeconds(86400),ZoneOffset.UTC));

    @BeforeEach void setup(){
        when(source.enabled()).thenReturn(true);
        when(identities.resolve("NSE","RELIANCE-EQ")).thenReturn(Optional.of(ISIN));
        when(calendar.expectedSlots(DAY,INTERVAL)).thenReturn(IntStream.range(0,75)
                .mapToObj(j->new ExpectedCandleSlot(OPEN.plusSeconds(j*300L),INTERVAL)).toList());
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",5,DAY,DAY)).thenReturn(rows());
    }
    private List<UpstoxAnalyticsSource.Candle> rows(){
        return IntStream.range(0,75).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                OPEN.plusSeconds(j*300L),PRICE,PRICE,PRICE,PRICE,100,0)).toList();
    }
    @Test void acceptsCompleteSessionWithPrivateProvenance(){
        var session=reader.read(instrument,DAY);
        assertThat(session.isin()).isEqualTo(ISIN);
        assertThat(session.candles()).hasSize(75).allMatch(c->"UPSTOX_OWNER_PRIVATE".equals(c.source()));
        assertThat(session.candles().getLast().candleTime()).isEqualTo(OPEN.plusSeconds(74*300L));
    }
    @Test void separatesAuctionFromContinuousSessionWithoutAcceptingMissingBars(){
        var date=LocalDate.of(2026,8,3);
        var open=date.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
        var augustReader=new OwnerPrivateUpstoxIntradaySessionReader(
                source,identities,calendar,Clock.fixed(open.plusSeconds(86400),ZoneOffset.UTC));
        when(calendar.expectedSlots(date,INTERVAL)).thenReturn(IntStream.range(0,75)
                .mapToObj(j->new ExpectedCandleSlot(open.plusSeconds(j*300L),INTERVAL)).toList());
        var providerBars=IntStream.range(0,75).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                open.plusSeconds(j*300L),PRICE,PRICE,PRICE,PRICE,j==72||j==73?0:100,0)).toList();
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",5,date,date)).thenReturn(providerBars);
        var session=augustReader.read(instrument,date);
        assertThat(session.candles()).hasSize(72);
        assertThat(session.candles().getLast().candleTime()).isEqualTo(open.plusSeconds(71*300L));

        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",5,date,date))
                .thenReturn(providerBars.stream().filter(row->!row.time().equals(open.plusSeconds(300))).toList());
        assertThatThrownBy(()->augustReader.read(instrument,date)).isInstanceOf(MarketDataException.class);
    }

    @Test void rejectsMissingClosingSlot(){
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",5,DAY,DAY))
                .thenReturn(rows().subList(0,74));
        assertThatThrownBy(()->reader.read(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
    @Test void rejectsZeroVolume(){
        var bars=new ArrayList<>(rows());
        bars.set(74,new UpstoxAnalyticsSource.Candle(OPEN.plusSeconds(74*300L),PRICE,PRICE,PRICE,PRICE,0,0));
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",5,DAY,DAY)).thenReturn(bars);
        assertThatThrownBy(()->reader.read(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
    private List<UpstoxAnalyticsSource.Candle> minuteRows(){
        return IntStream.range(0,375).mapToObj(j->new UpstoxAnalyticsSource.Candle(
                OPEN.plusSeconds(j*60L),PRICE.add(BigDecimal.valueOf(j)),
                PRICE.add(BigDecimal.valueOf(j+2)),PRICE.add(BigDecimal.valueOf(j-1)),
                PRICE.add(BigDecimal.valueOf(j+1)),j+1,0)).toList();
    }
    @Test void recoversExactlyFromAll375RealMinuteSlots(){
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",1,DAY,DAY)).thenReturn(minuteRows());
        var session=reader.recoverFromMinuteBars(instrument,DAY);
        assertThat(session.sourceIntervalMinutes()).isEqualTo(1);
        assertThat(session.candles()).hasSize(75);
        var bar=session.candles().getFirst();
        assertThat(bar.open()).isEqualByComparingTo("100");
        assertThat(bar.high()).isEqualByComparingTo("106");
        assertThat(bar.low()).isEqualByComparingTo("99");
        assertThat(bar.close()).isEqualByComparingTo("105");
        assertThat(bar.volume()).isEqualTo(15);
        assertThat(session.candles().getLast().candleTime()).isEqualTo(OPEN.plusSeconds(74*300L));
    }
    @Test void recoveryRejectsMissingMinute(){
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",1,DAY,DAY))
                .thenReturn(minuteRows().subList(0,374));
        assertThatThrownBy(()->reader.recoverFromMinuteBars(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
    @Test void recoveryRejectsDuplicateOrMisalignedMinute(){
        var bars=new ArrayList<>(minuteRows());bars.set(4,bars.get(3));
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",1,DAY,DAY)).thenReturn(bars);
        assertThatThrownBy(()->reader.recoverFromMinuteBars(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
    @Test void recoveryRejectsZeroVolumeFiveMinuteBucket(){
        var bars=new ArrayList<>(minuteRows());
        for(int i=0;i<5;i++){
            var b=bars.get(i);
            bars.set(i,new UpstoxAnalyticsSource.Candle(b.time(),b.open(),b.high(),b.low(),b.close(),0,0));
        }
        when(source.historicalEquityCandles("NSE_EQ|"+ISIN,"minutes",1,DAY,DAY)).thenReturn(bars);
        assertThatThrownBy(()->reader.recoverFromMinuteBars(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
    @Test void diagnosticsDistinguishMissingDuplicateAndZeroVolume(){
        var bars=new ArrayList<>(rows());
        bars.set(1,bars.get(0));
        var last=bars.getLast();
        bars.set(74,new UpstoxAnalyticsSource.Candle(last.time(),PRICE,PRICE,PRICE,PRICE,0,0));
        var q=OwnerPrivateUpstoxIntradaySessionReader.inspect(OPEN,5,bars,75);
        assertThat(q.expected()).isEqualTo(75);
        assertThat(q.received()).isEqualTo(75);
        assertThat(q.missing()).isEqualTo(1);
        assertThat(q.duplicate()).isEqualTo(1);
        assertThat(q.outOfOrder()).isEqualTo(1);
        assertThat(q.zeroVolume()).isEqualTo(1);
        assertThat(q.zeroVolumeBuckets()).isEqualTo(1);
    }
    @Test void diagnosticsDistinguishOffGridAndInvalidPrice(){
        var bars=new ArrayList<>(rows());
        bars.set(0,new UpstoxAnalyticsSource.Candle(OPEN.plusSeconds(1),PRICE,PRICE,PRICE,PRICE,100,0));
        bars.set(1,new UpstoxAnalyticsSource.Candle(OPEN.plusSeconds(300),PRICE,PRICE,PRICE,PRICE.add(BigDecimal.ONE),100,0));
        var q=OwnerPrivateUpstoxIntradaySessionReader.inspect(OPEN,5,bars,75);
        assertThat(q.offGrid()).isEqualTo(1);
        assertThat(q.missing()).isEqualTo(1);
        assertThat(q.invalidValues()).isEqualTo(1);
    }
    @Test void diagnosticsDistinguishMinuteZeroVolumeFromEmptyFiveMinuteBucket(){
        var bars=new ArrayList<>(minuteRows());
        for(int i=0;i<6;i++){
            var b=bars.get(i);
            bars.set(i,new UpstoxAnalyticsSource.Candle(b.time(),b.open(),b.high(),b.low(),b.close(),0,0));
        }
        var q=OwnerPrivateUpstoxIntradaySessionReader.inspect(OPEN,1,bars,75);
        assertThat(q.expected()).isEqualTo(375);
        assertThat(q.missing()).isZero();
        assertThat(q.zeroVolume()).isEqualTo(6);
        assertThat(q.zeroVolumeBuckets()).isEqualTo(1);
    }
    @Test void rejectsMissingIdentityBeforeFetching(){
        when(identities.resolve("NSE","RELIANCE-EQ")).thenReturn(Optional.empty());
        assertThatThrownBy(()->reader.read(instrument,DAY)).isInstanceOf(MarketDataException.class);
        verify(source,never()).historicalEquityCandles(anyString(),anyString(),anyInt(),any(),any());
    }
    @Test void rejectsChangedIdentityAfterFetching(){
        when(identities.resolve("NSE","RELIANCE-EQ")).thenReturn(Optional.of(ISIN),Optional.empty());
        assertThatThrownBy(()->reader.read(instrument,DAY)).isInstanceOf(MarketDataException.class);
    }
}
