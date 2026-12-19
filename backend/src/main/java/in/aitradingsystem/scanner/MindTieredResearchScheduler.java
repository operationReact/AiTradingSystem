package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import in.aitradingsystem.instrument.Instrument;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Bounded, opt-in research-only schedules using stored market evidence. */
@Service
public class MindTieredResearchScheduler {
    private static final Logger log=LoggerFactory.getLogger(MindTieredResearchScheduler.class);
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final ResearchScanRepository repository;
    private final ResearchScanService intraday;
    private final DailySwingScanService swing;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final boolean enabled;
    private final boolean dailyOnly;
    @Autowired
    public MindTieredResearchScheduler(ResearchScanRepository repository,ResearchScanService intraday,
        DailySwingScanService swing,MarketSessionCalendar calendar,Clock clock,
        @Value("${MIND_TIERED_RESEARCH_ENABLED:false}") boolean enabled,
        @Value("${MIND_DAILY_SWING_RESEARCH_ENABLED:true}") boolean dailyOnly) {
        this.repository=repository;this.intraday=intraday;this.swing=swing;this.calendar=calendar;this.clock=clock;this.enabled=enabled;this.dailyOnly=dailyOnly;
    }
    MindTieredResearchScheduler(ResearchScanRepository repository,ResearchScanService intraday,
        DailySwingScanService swing,MarketSessionCalendar calendar,Clock clock,boolean enabled) {
        this(repository,intraday,swing,calendar,clock,enabled,false);
    }
    private boolean ready() { return enabled && repository.mindUniverseEnforced(); }
    private MindRosterPolicy.Plan plan() { return MindRosterPolicy.plan(repository.mindRoster(),repository.mindStockLimit()); }
    @Scheduled(cron="0 */5 * * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void priority() {
        if (!ready() || !calendar.isInsideCashSession(clock.instant())) return;
        var now=clock.instant();
        var interval=HistoricalCandleInterval.FIVE_MINUTE;
        var stocks=readyStocks("PRIORITY",plan().priority(),interval,ResearchScanService.REQUIRED_CANDLES,
            completedIntradaySlot(now,interval,Duration.ofMinutes(5)),now);
        if (!stocks.isEmpty()) record("PRIORITY",intraday.runSelected(interval,stocks.size(),stocks));
    }
    @Scheduled(cron="30 0,30 * * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void active() {
        if (!ready() || !calendar.isInsideCashSession(clock.instant())) return;
        var now=clock.instant();
        var interval=HistoricalCandleInterval.FIFTEEN_MINUTE;
        var stocks=readyStocks("ACTIVE",plan().active(),interval,ResearchScanService.REQUIRED_CANDLES,
            completedIntradaySlot(now,interval,Duration.ofMinutes(15)),now);
        if (!stocks.isEmpty()) record("ACTIVE",intraday.runSelected(interval,stocks.size(),stocks));
    }
    @Scheduled(cron="0 30 18 * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void daily() {
        if (!ready()) return;
        var now=clock.instant().atZone(IST);
        var session=calendar.session(now.toLocalDate());
        if (!session.tradingDay() || now.toInstant().isBefore(session.close().toInstant())) return;
        runDaily(now.toInstant());
    }
    /** Research the latest closed daily bars ahead of the next cash session. */
    @Scheduled(cron="0 45 8 * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void premarketSwing() {
        if (!dailyOnly || !repository.mindUniverseEnforced()) return;
        var now=clock.instant().atZone(IST);
        var session=calendar.session(now.toLocalDate());
        if (!session.tradingDay() || !now.toInstant().isBefore(session.open().toInstant())) return;
        // The independent premarket pass includes positional strategies and records
        // blocked instruments instead of silently skipping missing daily data.
        var roster=plan().all();
        if(!roster.isEmpty())record("DAILY_ANALYSIS",swing.runIndependentDaily(roster.size(),roster));
    }
    private void runDaily(Instant now) {
        var strategies=swing.swingStrategies();
        if (strategies.isEmpty()) return;
        // Admit an instrument if any strategy has enough fresh bars. The swing
        // scan still checks each strategy's longer warm-up and full data quality.
        int required=strategies.stream().mapToInt(ScannerStrategy::minimumCandles).min().orElseThrow();
        var stocks=readyStocks("DAILY",plan().all(),HistoricalCandleInterval.ONE_DAY,required,
            swing.mostRecentCompletedDailySlot(now),now);
        if (!stocks.isEmpty()) record("DAILY",swing.runSelected(stocks.size(),stocks));
    }
    Instant completedIntradaySlot(Instant now,HistoricalCandleInterval interval,Duration step) {
        var day=now.atZone(IST).toLocalDate();
        return calendar.expectedSlots(day,interval).stream()
            .map(slot->slot.timestamp()).filter(at->!at.plus(step).isAfter(now))
            .max(Instant::compareTo).orElse(null);
    }

    private List<Instrument> readyStocks(String tier,List<Instrument> selected,
            HistoricalCandleInterval interval,int required,Instant latest,Instant now) {
        var eligible=repository.scheduledReadyStocks(selected,interval.name(),required,latest,now);
        log.info("Mind tier={} planned={} preflightReady={} excluded={}",tier,
            selected.size(),eligible.size(),selected.size()-eligible.size());
        return eligible;
    }

    private void record(String tier,ResearchScanSummary run) {
        log.info("Mind tier={} run={} status={} scanned={} candidates={}",tier,run.id(),run.status(),run.scannedCount(),run.candidateCount());
    }
}
