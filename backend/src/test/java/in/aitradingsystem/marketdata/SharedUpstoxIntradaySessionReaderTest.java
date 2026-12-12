package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource.Candle;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedUpstoxIntradaySessionReaderTest {
    private static final LocalDate DATE=LocalDate.of(2026,11,10);
    private static final Instant OPEN=Instant.parse("2026-11-10T03:45:00Z");
    private static final Instant NOW=Instant.parse("2026-11-11T08:00:00Z");
    private static final String KEY="NSE_EQ|INE002A01018";
    private static final BigDecimal PRICE=BigDecimal.valueOf(100);
    private final UUID listing=UUID.randomUUID();
    private final Instrument instrument=new Instrument(1,"NSE_CM","NSE","123",
            "FIXTURE-EQ","Fixture","EQ",null,null,1,BigDecimal.valueOf(0.05),UUID.randomUUID());
    private final List<ExpectedCandleSlot> slots=IntStream.range(0,75)
            .mapToObj(i->new ExpectedCandleSlot(OPEN.plusSeconds(i*300L),HistoricalCandleInterval.FIVE_MINUTE)).toList();
    private final List<Candle> rows=IntStream.range(0,75)
            .mapToObj(i->new Candle(OPEN.plusSeconds(i*300L),PRICE,PRICE,PRICE,PRICE,100,0)).toList();
    private final UpstoxAnalyticsSource source=mock(UpstoxAnalyticsSource.class);
    private final GoldenSourceRightsRepository rights=mock(GoldenSourceRightsRepository.class);
    private final GoldenListingIdentityRepository identities=mock(GoldenListingIdentityRepository.class);
    private final InstrumentMasterService instruments=mock(InstrumentMasterService.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final SharedUpstoxIntradaySessionReader reader=new SharedUpstoxIntradaySessionReader(
            source,rights,identities,instruments,calendar,Clock.fixed(NOW,ZoneOffset.UTC));

    private void permit(){
        when(source.enabled()).thenReturn(true);
        when(rights.isPermitted(eq("UPSTOX"),eq("historical_equity"),any(),eq(NOW))).thenReturn(true);
    }
    private void fixture(){
        permit();
        when(instruments.requireActiveInstrument(1)).thenReturn(instrument);
        when(calendar.expectedSlots(DATE,HistoricalCandleInterval.FIVE_MINUTE)).thenReturn(slots);
        when(identities.resolveExactSymbolAsOf(eq("ANGEL_ONE"),eq("NSE"),eq("123"),
                eq("FIXTURE-EQ"),any())).thenReturn(Optional.of(listing));
        when(identities.resolveAsOf(eq("UPSTOX"),eq("NSE"),eq(KEY),any())).thenReturn(Optional.of(listing));
        when(source.historicalEquityCandles(KEY,"minutes",5,DATE,DATE)).thenReturn(rows);
    }
    @Test void completeSessionMapsExactlyToCentralBacktestIdentity(){
        fixture();
        var bars=reader.prepare(1,KEY,DATE);
        assertEquals(75,bars.size());
        assertEquals(OPEN,bars.getFirst().candleTime());
        assertEquals(OPEN.plusSeconds(74*300L),bars.getLast().candleTime());
        assertTrue(bars.stream().allMatch(b->b.instrumentId()==1
                && b.catalogueVersion().equals(instrument.catalogueVersion())
                && b.symbolToken().equals("123") && b.interval().equals("FIVE_MINUTE")
                && b.source().equals(SharedFiveMinuteSessionValidator.SOURCE) && b.fetchedAt().equals(NOW)));
        verify(source).historicalEquityCandles(KEY,"minutes",5,DATE,DATE);
        verify(identities,times(75)).resolveAsOf(eq("UPSTOX"),eq("NSE"),eq(KEY),any());
    }
    @Test void noRightsOrDisabledSourceNeverFetches(){
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        when(source.enabled()).thenReturn(true);
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        verifyNoInteractions(instruments,calendar,identities);
        verify(source,never()).historicalEquityCandles(anyString(),anyString(),anyInt(),any(),any());
    }
    @Test void missingSharedDisplayRightBlocksEvenWhenOtherRightsExist(){
        permit();
        when(rights.isPermitted("UPSTOX","historical_equity",GoldenSourceRightsRepository.Use.END_USER_DISPLAY,NOW))
                .thenReturn(false);
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        verifyNoInteractions(instruments,calendar,identities);
    }
    @Test void differentListingInMidSessionBlocksProviderFetch(){
        fixture();
        when(identities.resolveAsOf("UPSTOX","NSE",KEY,OPEN.plusSeconds(30*300L)))
                .thenReturn(Optional.of(UUID.randomUUID()));
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        verify(source,never()).historicalEquityCandles(anyString(),anyString(),anyInt(),any(),any());
    }
    @Test void incompleteAndDuplicateBarsRejectWholeSession(){
        fixture();
        when(source.historicalEquityCandles(KEY,"minutes",5,DATE,DATE)).thenReturn(rows.subList(0,74));
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        var duplicate=new ArrayList<>(rows);
        duplicate.set(74,rows.get(73));
        when(source.historicalEquityCandles(KEY,"minutes",5,DATE,DATE)).thenReturn(duplicate);
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
    }
    @Test void zeroVolumeAndMalformedOhlcReject(){
        var invalid=new ArrayList<>(rows);
        invalid.set(0,new Candle(OPEN,PRICE,PRICE,PRICE,PRICE,0,0));
        assertThrows(MarketDataException.class,()->SharedFiveMinuteSessionValidator.prepare(instrument,DATE,slots,invalid,NOW));
        invalid.set(0,new Candle(OPEN,PRICE,PRICE,PRICE,PRICE.add(BigDecimal.ONE),100,0));
        assertThrows(MarketDataException.class,()->SharedFiveMinuteSessionValidator.prepare(instrument,DATE,slots,invalid,NOW));
    }
    @Test void revokedDuringFetchRejectsPreparedRows(){
        fixture();
        when(source.historicalEquityCandles(KEY,"minutes",5,DATE,DATE)).thenAnswer(call->{
            when(rights.isPermitted("UPSTOX","historical_equity",GoldenSourceRightsRepository.Use.RAW_RETENTION,NOW))
                    .thenReturn(false);
            return rows;
        });
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
    }
    @Test void nonstandardSessionAndCurrentDateNeverFetch(){
        fixture();
        when(calendar.expectedSlots(DATE,HistoricalCandleInterval.FIVE_MINUTE)).thenReturn(slots.subList(0,74));
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE));
        assertThrows(MarketDataException.class,()->reader.prepare(1,KEY,DATE.plusDays(1)));
        verify(source,never()).historicalEquityCandles(anyString(),anyString(),anyInt(),any(),any());
    }
}
