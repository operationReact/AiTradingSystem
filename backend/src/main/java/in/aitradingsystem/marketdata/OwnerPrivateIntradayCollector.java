package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Independent owner-only PAPER research ingestion. The existing shared
 * OwnerUniverseHistoryBackfill stays OFF when multiple customers are present.
 * These real provider bars never enter market_candle or the Golden Source.
 */
@Component
@ConditionalOnProperty(prefix="minttick.owner-feed",
    name={"enabled","private-intraday-enabled"},havingValue="true")
public class OwnerPrivateIntradayCollector {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter FORMAT=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private static final List<String> PILOT=List.of(
        "RELIANCE-EQ","TCS-EQ","INFY-EQ","HDFCBANK-EQ","AXISBANK-EQ");
    private final InstrumentMasterService instruments;
    private final AppAngelOneMarketFeedService feed;
    private final HistoricalCandleParser parser;
    private final OwnerPrivateIntradayRepository repository;
    private final Clock clock;
    private final String ownerSubject;
    private Instant retryAfter=Instant.EPOCH;
    private int providerFailures;
    private int next;
    private final MarketSessionCalendar calendar;
    private final OwnerIntradayHistoryPlan historyPlan;
    private int historyNext;
    private boolean historicalTurn;

    @org.springframework.beans.factory.annotation.Autowired
    public OwnerPrivateIntradayCollector(InstrumentMasterService instruments,
        AppAngelOneMarketFeedService feed,HistoricalCandleParser parser,
        OwnerPrivateIntradayRepository repository,
        @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject,
        MarketSessionCalendar calendar,
        @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_SYMBOLS:RELIANCE-EQ,TCS-EQ,INFY-EQ,HDFCBANK-EQ,AXISBANK-EQ}") String historySymbols,
        @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_INTERVALS:FIVE_MINUTE}") String historyIntervals,
        @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_FROM:}") String historyFrom,
        @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_THROUGH:}") String historyThrough) {
        this(instruments,feed,parser,repository,ownerSubject,Clock.systemUTC(),calendar,
            OwnerIntradayHistoryPlan.parse(historySymbols,historyIntervals,historyFrom,historyThrough,
                LocalDate.now(IST)));
    }

    OwnerPrivateIntradayCollector(InstrumentMasterService instruments,
        AppAngelOneMarketFeedService feed,HistoricalCandleParser parser,
        OwnerPrivateIntradayRepository repository,String ownerSubject,Clock clock,
        MarketSessionCalendar calendar,OwnerIntradayHistoryPlan historyPlan) {
        this.calendar=java.util.Objects.requireNonNull(calendar);
        this.historyPlan=historyPlan;
        this.instruments=instruments;
        this.feed=feed;
        this.parser=parser;
        this.repository=repository;
        this.ownerSubject=ownerSubject;
        this.clock=clock;
    }

    /** Stable, sanitized failure code. Provider messages and tokens are never recorded. */
    static String reasonCode(RuntimeException failure) {
        if (failure instanceof in.aitradingsystem.provider.angelone.AngelOneException angel) {
            String code = angel.code();
            return code != null && code.matches("[A-Z0-9_]{1,64}") ? code : "PROVIDER_FAILURE_UNSPECIFIED";
        }
        if (failure instanceof MarketDataException md && md.code() != null && md.code().matches("[A-Z0-9_]{1,64}")) {
            return md.code();
        }
        return "COLLECTOR_UNEXPECTED";
    }

    @Scheduled(fixedDelayString="${minttick.owner-feed.private-intraday-poll-ms:20000}")
    public synchronized void collectOne() {
        Instant now=clock.instant();
        if (now.isBefore(retryAfter) || ownerSubject.isBlank() || !feed.available()) return;
        // Historical collection is opt-in and shares the rolling collector's
        // global cooldown; at most one provider request per scheduler tick.
        historicalTurn=!historicalTurn;
        if (historicalTurn && historyPlan.slots()>0 && collectHistorical(now)) return;
        // A bounded real provider history read may include the current
        // session. Only *completed* 5m/1H intervals may enter the archive;
        // real-time LTP is never used to construct a candle.
        ZonedDateTime local=now.atZone(IST);
        boolean weekday=local.getDayOfWeek()!=DayOfWeek.SATURDAY
                && local.getDayOfWeek()!=DayOfWeek.SUNDAY;
        boolean currentSessionCandidate=weekday
                && !local.toLocalTime().isBefore(LocalTime.of(9,22))
                && local.toLocalTime().isBefore(LocalTime.of(15,40));
        boolean completedToday=weekday
                && !local.toLocalTime().isBefore(LocalTime.of(15,40));
        LocalDate through=currentSessionCandidate || completedToday
                ? local.toLocalDate() : local.toLocalDate().minusDays(1);
        LocalDate from=through.minusDays(13);
        Instant completenessCutoff=now.minus(Duration.ofMinutes(2));
        for (int checked=0;checked<PILOT.size()*2;checked++) {
            int slot=(next++)%(PILOT.size()*2);
            String symbol=PILOT.get(slot/2);
            String interval=slot%2==0?"FIVE_MINUTE":"ONE_HOUR";
            Instrument instrument=instruments.activeInstrumentBySymbol("NSE",symbol).orElse(null);
            if (instrument==null||!"NSE".equals(instrument.exchange())||
                    !symbol.equals(instrument.tradingSymbol())||
                    instrument.symbolToken()==null||
                    !instrument.symbolToken().matches("[0-9]{1,12}")) continue;
            String token=instrument.symbolToken();
            Duration minimumSpacing=currentSessionCandidate
                    ? ("FIVE_MINUTE".equals(interval)
                        ? Duration.ofMinutes(5) : Duration.ofMinutes(30))
                    : Duration.ofHours(12);
            if (!repository.claim(ownerSubject,token,interval,now,minimumSpacing)) continue;
            try {
                var raw=feed.historicalCandles("NSE",token,interval,
                    LocalDateTime.of(from,LocalTime.of(9,15)).format(FORMAT),
                    (currentSessionCandidate
                        ? LocalDateTime.of(through,local.toLocalTime())
                        : LocalDateTime.of(through,LocalTime.of(15,30)))
                            .format(FORMAT));
                var bars=parser.parse(raw);
                if (bars.size()>2000) throw new MarketDataException("HISTORY_RESPONSE_OVERSIZE","Provider history exceeds bounded response");
                var completed=completedCalendarBars(bars,from,through,interval,completenessCutoff);
                repository.save(ownerSubject,token,symbol,interval,through,now,completed);
                providerFailures=0;
                return;
            } catch (RuntimeException providerError) {
                // Keep the sanitized upstream code so each failure class is observable.
                repository.failed(ownerSubject,token,interval,reasonCode(providerError));
                backoff(now,providerError);
                return;
            }
        }
    }

    /**
     * Only actual calendar slots may enter the rolling archive. A truncated final
     * hourly bar ends at the exchange close, not an hour after its start.
     * An exact session-close timestamp is not a cash-session candle start;
     * ignore that boundary record without shifting or manufacturing any candle.
     * Other unexpected slots fail closed with an observable reason.
     */
    private List<HistoricalCandleParser.CandleValues> completedCalendarBars(
            List<HistoricalCandleParser.CandleValues> bars,LocalDate from,LocalDate through,
            String interval,Instant cutoff) {
        var step="FIVE_MINUTE".equals(interval)?Duration.ofMinutes(5):Duration.ofHours(1);
        var expected=new java.util.HashMap<Instant,Instant>();
        var closeBoundaries=new HashSet<Instant>();
        for(LocalDate day=from;!day.isAfter(through);day=day.plusDays(1)) {
            var session=calendar.session(day);
            if(!session.tradingDay()) continue;
            Instant close=session.close().toInstant();
            closeBoundaries.add(close);
            for(var slot:calendar.expectedSlots(day,HistoricalCandleInterval.valueOf(interval))) {
                Instant nominal=slot.timestamp().plus(step);
                expected.put(slot.timestamp(),nominal.isAfter(close)?close:nominal);
            }
        }
        var completed=new ArrayList<HistoricalCandleParser.CandleValues>();
        Instant previous=null;
        for(var bar:bars) {
            Instant at=bar.candleTime();
            if(previous!=null&&!at.isAfter(previous))
                throw new MarketDataException("HISTORY_TIMESTAMP_ORDER","Nonascending provider timestamps");
            previous=at;
            if(closeBoundaries.contains(at)) continue;
            Instant ends=expected.get(at);
            if(ends==null)
                throw new MarketDataException("HISTORY_OFF_CALENDAR_SLOT","Unexpected provider candle timestamp");
            if(!ends.isAfter(cutoff)) completed.add(bar);
        }
        return completed;
    }

    private boolean collectHistorical(Instant now) {
        int instrumentsPerWindow=historyPlan.symbols().size()*historyPlan.intervals().size();
        // Bound database/metadata work even after most windows are complete.
        for (int checked=0;checked<Math.min(20,historyPlan.slots());checked++) {
            int slot=Math.floorMod(historyNext++,historyPlan.slots());
            var window=historyPlan.windows().get(slot/instrumentsPerWindow);
            int within=slot%instrumentsPerWindow;
            String symbol=historyPlan.symbols().get(within/historyPlan.intervals().size());
            var interval=historyPlan.intervals().get(within%historyPlan.intervals().size());
            if (!window.through().isBefore(now.atZone(IST).toLocalDate())) continue;
            Instrument instrument=instruments.activeInstrumentBySymbol("NSE",symbol).orElse(null);
            if (instrument==null || !"NSE".equals(instrument.exchange())
                    || !symbol.equals(instrument.tradingSymbol()) || instrument.symbolToken()==null
                    || !instrument.symbolToken().matches("[0-9]{1,12}")) continue;
            Set<Instant> expected=new HashSet<>();
            for (LocalDate day=window.from();!day.isAfter(window.through());day=day.plusDays(1)) {
                for (var candle:calendar.expectedSlots(day,interval)) expected.add(candle.timestamp());
            }
            if (expected.isEmpty()) continue;
            String token=instrument.symbolToken();
            if (!repository.claimHistory(ownerSubject,token,interval.name(),window.from(),window.through(),now)) continue;
            try {
                var raw=feed.historicalCandles("NSE",token,interval.name(),
                    LocalDateTime.of(window.from(),LocalTime.of(9,15)).format(FORMAT),
                    LocalDateTime.of(window.through(),LocalTime.of(15,30)).format(FORMAT));
                var bars=parser.parse(raw);
                if (bars.size()>2000) throw new MarketDataException("HISTORY_RESPONSE_OVERSIZE","Provider history exceeds bounded response");
                var completed=completedCalendarBars(bars,window.from(),window.through(),
                    interval.name(),now.minus(Duration.ofMinutes(2)));
                int present=(int)completed.stream().filter(bar->bar.volume()>0).count();
                repository.saveHistory(ownerSubject,token,symbol,interval.name(),
                    window.from(),window.through(),now,completed,expected.size(),present);
                providerFailures=0;
                return true;
            } catch (RuntimeException providerError) {
                repository.failHistory(ownerSubject,token,interval.name(),window.from(),
                    window.through(),now,reasonCode(providerError));
                backoff(now,providerError);
                return true;
            }
        }
        return false;
    }

    private void backoff(Instant now,RuntimeException providerError) {
        providerFailures=Math.min(6,providerFailures+1);
        long seconds=Math.min(3600,60L<<providerFailures);
        if (providerError instanceof in.aitradingsystem.provider.angelone.AngelOneException angel
                && angel.kind()==in.aitradingsystem.provider.angelone.AngelOneException.Kind.RATE_LIMITED) {
            seconds=Math.max(900L,seconds);
        }
        retryAfter=now.plus(Duration.ofSeconds(seconds));
    }
}
