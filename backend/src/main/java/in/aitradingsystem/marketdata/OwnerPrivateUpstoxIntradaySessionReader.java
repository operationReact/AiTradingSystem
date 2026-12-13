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
import java.util.HashSet;
import org.slf4j.LoggerFactory;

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
                ||!"RELIANCE-EQ".equals(instrument.tradingSymbol())
                ||instrument.symbolToken()==null||instrument.symbolToken().isBlank()
                ||instrument.catalogueVersion()==null||date==null
                ||!date.isBefore(LocalDate.now(clock.withZone(INDIA))))
            throw rejected("PRIVATE_SESSION_NOT_AVAILABLE");
        var isin=identities.resolve("NSE",instrument.tradingSymbol())
                .filter(s->s.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]"))
                .orElseThrow(()->rejected("UPSTOX_ISIN_MAPPING_UNAVAILABLE"));
        var slots=RelianceContinuousSession.expectedSlots(calendar,date);
        int barCount=RelianceContinuousSession.fiveMinuteBars(date);
        var open=date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        if(slots.size()!=barCount)throw rejected("NONSTANDARD_SESSION");
        for(int j=0;j<barCount;j++)
            if(slots.get(j)==null||slots.get(j).interval()!=INTERVAL
                    ||!open.plusSeconds(j*300L).equals(slots.get(j).timestamp()))
                throw rejected("NONSTANDARD_SESSION");
        // Diagnostic counts are local operational telemetry only, never raw
        // provider payloads, credentials, prices, or account identifiers.
        List<Candle> rows;
        try {
            rows=source.historicalEquityCandles("NSE_EQ|"+isin,"minutes",sourceMinutes,date,date);
        } catch (IllegalStateException failure) {
            if ("UPSTOX_INVALID_CANDLES".equals(failure.getMessage()))
                LoggerFactory.getLogger(getClass()).warn(
                    "Private history validation: date={}, interval={}, stage=PROVIDER_PARSER, reason=INVALID_PROVIDER_ROWS",
                    date,sourceMinutes);
            throw failure;
        }
        if (rows != null) {
            rows = rows.stream().filter(row -> {
                if (row == null || row.time() == null) return true;
                var local = row.time().atZone(INDIA);
                return !date.equals(local.toLocalDate())
                        || !RelianceContinuousSession.isAuctionTime(date, local.toLocalTime());
            }).toList();
        }
        var quality=inspect(open,sourceMinutes,rows,barCount);
        try {
            if(sourceMinutes==1)rows=aggregateMinutes(open,rows,barCount);
        } catch (MarketDataException failure) {
            report(date,sourceMinutes,"MINUTE_AGGREGATION",quality);
            throw failure;
        }
        if(!identities.resolve("NSE",instrument.tradingSymbol()).filter(isin::equals).isPresent())
            throw rejected("UPSTOX_ISIN_MAPPING_CHANGED");
        // Reuse the exact strict slot/price/volume validation. Relabel the
        // ephemeral result before returning it; never write to shared storage.
        List<MarketCandle> validated;
        try {
            validated=SharedFiveMinuteSessionValidator.prepareExactSession(instrument,date,slots,rows,clock.instant(),barCount);
        } catch (MarketDataException failure) {
            report(date,sourceMinutes,"FINAL_FIVE_MINUTE_VALIDATION",quality);
            throw failure;
        }
        var privateRows=validated.stream().map(c->new MarketCandle(0,c.instrumentId(),c.exchange(),
                c.tradingSymbol(),c.symbolToken(),c.catalogueVersion(),c.interval(),
                c.candleTime(),c.open(),c.high(),c.low(),c.close(),c.volume(),SOURCE,c.fetchedAt())).toList();
        return new Session(isin,date,privateRows,sourceMinutes);
    }

    record Quality(int expected,int received,int missing,int duplicate,int offGrid,
                   int outOfOrder,int zeroVolume,int invalidValues,int zeroVolumeBuckets) {}

    static Quality inspect(Instant open,int interval,List<Candle> rows,int barCount){
        int expected=barCount*5/interval;
        int received=rows==null?0:rows.size();
        int duplicate=0,offGrid=0,order=0,zero=0,invalid=0;
        var seen=new HashSet<Instant>();
        var slots=new HashSet<Integer>();
        var positiveBuckets=new HashSet<Integer>();
        var bucketCounts=new int[barCount];
        Instant previous=null;
        for(var row:rows==null?List.<Candle>of():rows){
            if(row==null){invalid++;continue;}
            var t=row.time();
            if(t==null){offGrid++;}
            else{
                if(!seen.add(t))duplicate++;
                if(previous!=null&&!t.isAfter(previous))order++;
                previous=t;
                long seconds=t.getEpochSecond()-open.getEpochSecond();
                if(t.getNano()!=open.getNano()||seconds<0||seconds>=barCount*300L||seconds%(interval*60L)!=0)
                    offGrid++;
                else{
                    int slot=(int)(seconds/(interval*60L));
                    if(slots.add(slot))bucketCounts[slot*interval/5]++;
                    if(row.volume()>0)positiveBuckets.add(slot*interval/5);
                }
            }
            if(row.volume()==0)zero++;
            if(row.volume()<0||row.openInterest()<0||row.open()==null||row.high()==null
                ||row.low()==null||row.close()==null||row.low().signum()<=0
                ||row.open().compareTo(row.low())<0||row.close().compareTo(row.low())<0
                ||row.high().compareTo(row.open())<0||row.high().compareTo(row.close())<0)
                invalid++;
        }
        int zeroBuckets=0;
        for(int j=0;j<barCount;j++)
            if(bucketCounts[j]==5/interval&&!positiveBuckets.contains(j))zeroBuckets++;
        return new Quality(expected,received,expected-slots.size(),duplicate,offGrid,order,zero,invalid,zeroBuckets);
    }

    private void report(LocalDate date,int interval,String stage,Quality q){
        LoggerFactory.getLogger(getClass()).warn(
            "Private history validation: date={}, interval={}, stage={}, expected={}, received={}, missing={}, duplicates={}, offGrid={}, outOfOrder={}, zeroVolume={}, invalidValues={}, zeroVolumeBuckets={}",
            date,interval,stage,q.expected(),q.received(),q.missing(),q.duplicate(),q.offGrid(),
            q.outOfOrder(),q.zeroVolume(),q.invalidValues(),q.zeroVolumeBuckets());
    }

    // Entire session must come from the same resolution. No gap filling or
    // interpolation, no mixing native five-minute and derived candles.
    private static List<Candle> aggregateMinutes(Instant open,List<Candle> rows,int barCount){
        if(rows==null||rows.size()!=barCount*5)
            throw new MarketDataException("SHARED_INTRADAY_SESSION_REJECTED","INCOMPLETE_OR_NONSTANDARD_SESSION");
        var result=new ArrayList<Candle>(barCount);
        for(int j=0;j<barCount;j++){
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
