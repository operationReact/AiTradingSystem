package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import in.aitradingsystem.provider.upstox.UpstoxNseEquityIsinSource;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;

/**
 * Explicitly enabled, single-instrument private research acquisition.
 * One completed session per tick; no orders, shared data or certification.
 */
@Component
@ConditionalOnProperty(name="MINTTICK_UPSTOX_OWNER_PRIVATE_INTRADAY_ENABLED",havingValue="true")
public class OwnerPrivateUpstoxIntradayCollector {
    private static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    private static final String SYMBOL="RELIANCE-EQ";
    private final InstrumentMasterService instruments;
    private final UpstoxAnalyticsSource source;
    private final UpstoxNseEquityIsinSource identities;
    private final MarketSessionCalendar calendar;
    private final OwnerPrivateUpstoxIntradayArchive archive;
    private final OwnerPrivateUpstoxIntradaySessionReader reader;
    private final Clock clock;
    private final String owner,mode,from,through;
    private Instant retryAfter=Instant.EPOCH;

    public OwnerPrivateUpstoxIntradayCollector(InstrumentMasterService instruments,
            UpstoxAnalyticsSource source,UpstoxNseEquityIsinSource identities,
            MarketSessionCalendar calendar,OwnerPrivateUpstoxIntradayArchive archive,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner,
            @Value("${TRADING_MODE:}") String mode,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_FROM:}") String from,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_THROUGH:}") String through){
        this.instruments=instruments;this.source=source;this.identities=identities;
        this.calendar=calendar;this.archive=archive;this.clock=clock;
        this.reader=new OwnerPrivateUpstoxIntradaySessionReader(source,identities,calendar,clock);
        this.owner=owner;this.mode=mode;this.from=from;this.through=through;
    }

    @Scheduled(initialDelay=30000,fixedDelay=30000)
    public synchronized void collectOne(){
        if(!"PAPER".equals(mode)||owner==null||owner.isBlank()||owner.length()>200
                ||!source.enabled()||clock.instant().isBefore(retryAfter))return;
        LocalDate start,end;
        try{start=LocalDate.parse(from);end=LocalDate.parse(through);}
        catch(RuntimeException invalid){return;}
        if(start.isAfter(end)||ChronoUnit.DAYS.between(start,end)>150
                ||!end.isBefore(LocalDate.now(clock.withZone(INDIA))))return;
        var instrument=instruments.activeInstrumentBySymbol("NSE",SYMBOL).orElse(null);
        if(instrument==null||!"NSE_CM".equals(instrument.exchangeSegment())
                ||!"NSE".equals(instrument.exchange())||!SYMBOL.equals(instrument.tradingSymbol()))return;
        var isin=identities.resolve("NSE",SYMBOL).orElse(null);
        if(isin==null)return;
        for(var day:calendar.expectedSessionDates(start,end,HistoricalCandleInterval.FIVE_MINUTE)){
            if(calendar.expectedSlots(day,HistoricalCandleInterval.FIVE_MINUTE).size()!=75)continue;
            var attempt=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            if(!archive.claim(owner,isin,day,attempt))continue;
            try{
                var session=reader.read(instrument,day);
                if(!instrument.equals(instruments.activeInstrumentBySymbol("NSE",SYMBOL).orElse(null)))
                    throw new IllegalStateException("Private catalogue changed");
                archive.save(owner,isin,day,attempt,session);
            }catch(RuntimeException failure){
                archive.fail(owner,isin,day,attempt);
                // A malformed individual session must not block later valid sessions.
                // Keep provider-wide throttling for transport, authorization, rate
                // limits and unexpected failures; never log raw provider messages.
                boolean sessionRejected=isSessionDataRejection(failure);
                if(!sessionRejected)retryAfter=clock.instant().plusSeconds(900);
                LoggerFactory.getLogger(getClass()).warn(
                        "Owner private Upstox intraday session rejected: date={}, category={}",
                        day,sessionRejected?"SESSION_DATA":"SOURCE_OR_STORAGE");
            }
            return;
        }
    }
    private static boolean isSessionDataRejection(RuntimeException failure){
        if(failure instanceof MarketDataException rejected){
            return "SHARED_INTRADAY_SESSION_REJECTED".equals(rejected.code())
                    && ("INCOMPLETE_OR_NONSTANDARD_SESSION".equals(rejected.getMessage())
                    ||"INVALID_OR_MISALIGNED_CANDLE".equals(rejected.getMessage()));
        }
        return failure instanceof IllegalStateException
                && "UPSTOX_INVALID_CANDLES".equals(failure.getMessage());
    }
}
