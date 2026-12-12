package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.GoldenListingIdentityRepository;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Dormant, bounded preparation stage: no Spring registration, public route,
 * scheduler or storage. Never reads an owner-private dataset or customer token.
 * Shared-table use would require independent rights for all its consumers.
 */
final class SharedUpstoxIntradaySessionReader {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private final UpstoxAnalyticsSource source;
    private final GoldenSourceRightsRepository rights;
    private final GoldenListingIdentityRepository identities;
    private final InstrumentMasterService instruments;
    private final MarketSessionCalendar calendar;
    private final Clock clock;

    SharedUpstoxIntradaySessionReader(UpstoxAnalyticsSource source,
            GoldenSourceRightsRepository rights, GoldenListingIdentityRepository identities,
            InstrumentMasterService instruments, MarketSessionCalendar calendar, Clock clock) {
        this.source=Objects.requireNonNull(source);
        this.rights=Objects.requireNonNull(rights);
        this.identities=Objects.requireNonNull(identities);
        this.instruments=Objects.requireNonNull(instruments);
        this.calendar=Objects.requireNonNull(calendar);
        this.clock=Objects.requireNonNull(clock);
    }

    List<MarketCandle> prepare(long instrumentId, String upstoxKey, LocalDate session) {
        if(instrumentId<1 || upstoxKey==null || !upstoxKey.matches("NSE_EQ\\|[A-Z0-9]{12}")
                || session==null || !session.isBefore(LocalDate.now(clock.withZone(INDIA)))) {
            throw rejected("INVALID_OR_UNFINISHED_SESSION");
        }
        requireRights();
        var instrument=instruments.requireActiveInstrument(instrumentId);
        if(!"NSE".equals(instrument.exchange()) || !"NSE_CM".equals(instrument.exchangeSegment())
                || instrument.tradingSymbol()==null || !instrument.tradingSymbol().endsWith("-EQ")
                || instrument.symbolToken()==null || instrument.symbolToken().isBlank()
                || instrument.catalogueVersion()==null) throw rejected("UNSUPPORTED_INSTRUMENT");
        var slots=calendar.expectedSlots(session,HistoricalCandleInterval.FIVE_MINUTE);
        if(slots.size()!=75) throw rejected("NONSTANDARD_SESSION");
        var open=session.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        UUID listing=null;
        for(int j=0;j<75;j++){
            var at=open.plusSeconds(j*300L);
            var slot=slots.get(j);
            if(slot==null || slot.interval()!=HistoricalCandleInterval.FIVE_MINUTE
                    || !at.equals(slot.timestamp())) throw rejected("NONSTANDARD_SESSION");
            var target=identities.resolveExactSymbolAsOf("ANGEL_ONE","NSE",
                    instrument.symbolToken(),instrument.tradingSymbol(),at);
            var upstream=identities.resolveAsOf("UPSTOX","NSE",upstoxKey,at);
            if(target.isEmpty() || !target.equals(upstream)
                    || (listing!=null && !listing.equals(target.get()))) throw rejected("LISTING_IDENTITY_NOT_VERIFIED");
            listing=target.get();
        }
        // Re-check after identity lookups, before touching the provider.
        requireRights();
        var rows=source.historicalEquityCandles(upstoxKey,"minutes",5,session,session);
        requireRights();
        var current=instruments.requireActiveInstrument(instrumentId);
        if(!instrument.equals(current)) throw rejected("CATALOGUE_CHANGED_DURING_FETCH");
        return SharedFiveMinuteSessionValidator.prepare(instrument,session,slots,rows,clock.instant());
    }

    private void requireRights(){
        if(!source.enabled()) throw rejected("SOURCE_DISABLED");
        var at=clock.instant();
        for(var use:GoldenSourceRightsRepository.Use.values()){
            if(!rights.isPermitted("UPSTOX","historical_equity",use,at)) throw rejected("SHARED_DATA_RIGHTS_NOT_VERIFIED");
        }
    }

    private static MarketDataException rejected(String reason){
        return new MarketDataException("SHARED_INTRADAY_PREPARATION_REJECTED",reason);
    }
}
