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
        OwnerPrivateIntradayRepository repository,String ownerSubject,Clock clock) {
        this(instruments,feed,parser,repository,ownerSubject,clock,null,
            new OwnerIntradayHistoryPlan(List.of(),List.of(),List.of()));
    }

    OwnerPrivateIntradayCollector(InstrumentMasterService instruments,
        AppAngelOneMarketFeedService feed,HistoricalCandleParser parser,
        OwnerPrivateIntradayRepository repository,String ownerSubject,Clock clock,
        MarketSessionCalendar calendar,OwnerIntradayHistoryPlan historyPlan) {
        this.calendar=calendar;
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
        MarketSession session=calendar==null?null:calendar.session(local.toLocalDate());
        boolean tradingDay=session==null?weekday:session.tradingDay();
        LocalTime sessionOpen=session==null?LocalTime.of(9,15):session.open().toLocalTime();
        LocalTime sessionClose=session==null?LocalTime.of(15,30):session.close().toLocalTime();
        // Poll through the close settlement period so a final shortened hourly bar
        // does not have to wait for the overnight 12-hour cooldown.
        LocalTime pollingEnd=sessionClose.plusMinutes(40);
        boolean currentSessionCandidate=tradingDay
                && !local.toLocalTime().isBefore(sessionOpen.plusMinutes(7))
                && local.toLocalTime().isBefore(pollingEnd);
        boolean completedToday=tradingDay
                && !local.toLocalTime().isBefore(pollingEnd);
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
                LocalTime throughClose=calendar==null?LocalTime.of(15,30):
                    calendar.session(through).close().toLocalTime();
                LocalTime requestEnd=currentSessionCandidate && local.toLocalTime().isBefore(throughClose)
                    ?local.toLocalTime():throughClose;
                var raw=feed.historicalCandles("NSE",token,interval,
                    LocalDateTime.of(from,LocalTime.of(9,15)).format(FORMAT),
                    LocalDateTime.of(through,requestEnd).format(FORMAT));
                var bars=parser.parse(raw);
                if (bars.size()>2000) throw new IllegalStateException("Oversize source");
                Instant previous=null;
                var completed=new ArrayList<HistoricalCandleParser.CandleValues>();
                Duration duration="FIVE_MINUTE".equals(interval)
                        ? Duration.ofMinutes(5) : Duration.ofHours(1);
                var expectedByDate=new java.util.HashMap<LocalDate,Set<Instant>>();
                var sessionsByDate=new java.util.HashMap<LocalDate,MarketSession>();
                for (var bar:bars) {
                    var date=bar.candleTime().atZone(IST).toLocalDate();
                    var time=bar.candleTime().atZone(IST).toLocalTime();
                    if (date.isBefore(from)||date.isAfter(through)||
                            time.isBefore(LocalTime.of(9,15))||
                            time.isAfter(LocalTime.of(15,30))||
                            previous!=null&&!bar.candleTime().isAfter(previous)) {
                        throw new IllegalStateException("Invalid private intraday timestamps");
                    }
                    previous=bar.candleTime();
                    // Provider responses may contain auction or off-grid rows.
                    // Preserve the valid real rows without importing those timestamps.
                    Instant end=bar.candleTime().plus(duration);
                    if (calendar!=null) {
                        var expected=expectedByDate.computeIfAbsent(date,d->{
                            Set<Instant> slots=new HashSet<>();
                            for(var expectedSlot:calendar.expectedSlots(d,HistoricalCandleInterval.valueOf(interval))) {
                                slots.add(expectedSlot.timestamp());
                            }
                            return slots;
                        });
                        if (!expected.contains(bar.candleTime())) continue;
                        var daySession=sessionsByDate.computeIfAbsent(date,calendar::session);
                        if (end.isAfter(daySession.close().toInstant())) end=daySession.close().toInstant();
                    }
                    // The last interval may be shorter than its nominal duration.
                    // The actual exchange close plus the settlement margin is authoritative.
                    if (!end.isAfter(completenessCutoff)) completed.add(bar);
                }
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
                if (bars.size()>2000) throw new IllegalStateException("Oversize source");
                Set<Instant> seen=new HashSet<>();
                int present=0;
                Instant previous=null;
                for (var bar:bars) {
                    if (!expected.contains(bar.candleTime()) || !seen.add(bar.candleTime())
                            || (previous!=null && !bar.candleTime().isAfter(previous))) {
                        throw new IllegalStateException("Unexpected private history timestamp");
                    }
                    previous=bar.candleTime();
                    if (bar.volume()>0) present++;
                }
                repository.saveHistory(ownerSubject,token,symbol,interval.name(),
                    window.from(),window.through(),now,bars,expected.size(),present);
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
