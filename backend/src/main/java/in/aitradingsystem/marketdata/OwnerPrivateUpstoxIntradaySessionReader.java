package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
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

    record Session(String isin,LocalDate date,List<MarketCandle> candles){
        Session { candles=List.copyOf(candles); }
    }

    Session read(Instrument instrument,LocalDate date){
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
        var rows=source.historicalEquityCandles("NSE_EQ|"+isin,"minutes",5,date,date);
        if(!identities.resolve("NSE",instrument.tradingSymbol()).filter(isin::equals).isPresent())
            throw rejected("UPSTOX_ISIN_MAPPING_CHANGED");
        // Reuse the exact strict slot/price/volume validation. Relabel the
        // ephemeral result before returning it; never write to shared storage.
        var validated=SharedFiveMinuteSessionValidator.prepare(instrument,date,slots,rows,clock.instant());
        var privateRows=validated.stream().map(c->new MarketCandle(0,c.instrumentId(),c.exchange(),
                c.tradingSymbol(),c.symbolToken(),c.catalogueVersion(),c.interval(),
                c.candleTime(),c.open(),c.high(),c.low(),c.close(),c.volume(),SOURCE,c.fetchedAt())).toList();
        return new Session(isin,date,privateRows);
    }

    private static MarketDataException rejected(String reason){
        return new MarketDataException("OWNER_PRIVATE_UPSTOX_SESSION_REJECTED",reason);
    }
}
