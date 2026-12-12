package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.ArrayList;
import java.time.Instant;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource.Candle;
import java.util.Objects;

/**
 * Bounded owner-private research preparation only. No Spring registration,
 * shared storage, historical listing attestation, order or certification.
 * Caller must enforce the existing owner binding and private data custody.
 * A complete Upstox session is preferred to splicing two broker series.
 */
final class OwnerPrivateUpstoxIntradaySessionReader {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    static final String SOURCE="UPSTOX_OWNER_PRIVATE";
    private final UpstoxAnalyticsSource source;
    private final UpstoxNseEquityIsinSource identities;
    private final MarketSessionCalendar calendar;
    private final Clock clock;

    OwnerPrivateUpstoxIntradaySessionReader(UpstoxAnalyticsSource source,
            UpstoxNseEquityIsinSource identities,MarketSessionCalendar calendar,Clock clock){
        this.source=Objects.requireNonNull(source);
        this.identities=Objects.requireNonNull(identities);
        this.calendar=Objects.requireNonNull(calendar);
        this.clock=Objects.requireNonNull(clock);
    }

    record Session(String isin,LocalDate date,List<MarketCandle> candles,int sourceIntervalMinutes){
        Session { candles=List.copyOf(candles); if(sourceIntervalMinutes!=1&&sourceIntervalMinutes!=5)throw new IllegalArgumentException("Invalid source interval"); }
        Session(String isin,LocalDate date,List<MarketCandle> candles){this(isin,date,candles,5);}
    }

    Session read(Instrument instrument,LocalDate date){return read(instrument,date,5);}

    Session recoverFromMinuteBars(Instrument instrument,LocalDate date){return read(instrument,date,1);}

    private Session read(Instrument instrument,LocalDate date,int sourceMinutes){
        if(!source.enabled()||instrument==null||instrument.id()<1
                ||!"NSE".equals(instrument.exchange())||!"NSE_CM".equals(instrument.exchangeSegment())
                ||instrument.tradingSymbol()==null||!instrument.tradingSymbol().endsWith("-EQ")
                ||instrument.symbolToken()==null||instrument.symbolToken().isBlank()
                ||instrument.catalogueVersion()==null||date==null
                ||!date.isBefore(LocalDate.now(clock.withZone(INDIA))))
            throw rejected("PRIVATE_SESSION_NOT_AVAILABLE");
        var isin=identities.resolve("NSE",instrument.tradingSymbol())
                .filter(s->s.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]"))
                .orElseThrow(()->rejected("UPSTOX_ISIN_MAPPING_UNAVAILABLE"));
        var slots=calendar.expectedSlots(date,INTERVAL);
        var open=date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        if(slots.size()!=75)throw rejected("NONSTANDARD_SESSION");
        for(int j=0;j<75;j++)
            if(slots.get(j)==null||slots.get(j).interval()!=INTERVAL
                    ||!open.plusSeconds(j*300L).equals(slots.get(j).timestamp()))
                throw rejected("NONSTANDARD_SESSION");
        var rows=source.historicalEquityCandles("NSE_EQ|"+isin,"minutes",sourceMinutes,date,date);
        if(sourceMinutes==1)rows=aggregateMinutes(open,rows);
        if(!identities.resolve("NSE",instrument.tradingSymbol()).filter(isin::equals).isPresent())
            throw rejected("UPSTOX_ISIN_MAPPING_CHANGED");
        // Reuse the exact strict slot/price/volume validation. Relabel the
        // ephemeral result before returning it; never write to shared storage.
        var validated=SharedFiveMinuteSessionValidator.prepare(instrument,date,slots,rows,clock.instant());
        var privateRows=validated.stream().map(c->new MarketCandle(0,c.instrumentId(),c.exchange(),
                c.tradingSymbol(),c.symbolToken(),c.catalogueVersion(),c.interval(),
                c.candleTime(),c.open(),c.high(),c.low(),c.close(),c.volume(),SOURCE,c.fetchedAt())).toList();
        return new Session(isin,date,privateRows,sourceMinutes);
    }

    // Entire session must come from the same resolution. No gap filling or
    // interpolation, no mixing native five-minute and derived candles.
    static List<Candle> aggregateMinutes(Instant open,List<Candle> rows){
        if(rows==null||rows.size()!=375)
            throw new MarketDataException("SHARED_INTRADAY_SESSION_REJECTED","INCOMPLETE_OR_NONSTANDARD_SESSION");
        var result=new ArrayList<Candle>(75);
        for(int j=0;j<75;j++){
            var first=rows.get(j*5);
            var last=rows.get(j*5+4);
            java.math.BigDecimal high=null,low=null;
            long volume=0;
            for(int k=0;k<5;k++){
                var row=rows.get(j*5+k);
                if(row==null||!open.plusSeconds((j*5L+k)*60L).equals(row.time())
                    ||row.open()==null||row.high()==null||row.low()==null||row.close()==null
                    ||row.low().signum()<=0||row.open().compareTo(row.low())<0
                    ||row.close().compareTo(row.low())<0||row.high().compareTo(row.open())<0
                    ||row.high().compareTo(row.close())<0||row.volume()<0||row.openInterest()<0)
                    throw new MarketDataException("SHARED_INTRADAY_SESSION_REJECTED","INVALID_OR_MISALIGNED_CANDLE");
                high=high==null?row.high():high.max(row.high());
                low=low==null?row.low():low.min(row.low());
                try{volume=Math.addExact(volume,row.volume());}
                catch(ArithmeticException overflow){
                    throw new MarketDataException("SHARED_INTRADAY_SESSION_REJECTED","INVALID_OR_MISALIGNED_CANDLE");
                }
            }
            result.add(new Candle(first.time(),first.open(),high,low,last.close(),volume,last.openInterest()));
        }
        return List.copyOf(result);
    }

    private static MarketDataException rejected(String reason){
        return new MarketDataException("OWNER_PRIVATE_UPSTOX_SESSION_REJECTED",reason);
    }
}
