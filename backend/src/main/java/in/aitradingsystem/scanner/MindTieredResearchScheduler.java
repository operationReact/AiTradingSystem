package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    public MindTieredResearchScheduler(ResearchScanRepository repository,ResearchScanService intraday,
        DailySwingScanService swing,MarketSessionCalendar calendar,Clock clock,
        @Value("${MIND_TIERED_RESEARCH_ENABLED:false}") boolean enabled) {
        this.repository=repository;this.intraday=intraday;this.swing=swing;this.calendar=calendar;this.clock=clock;this.enabled=enabled;
    }
    private boolean ready() { return enabled && repository.mindUniverseEnforced(); }
    private MindRosterPolicy.Plan plan() { return MindRosterPolicy.plan(repository.mindRoster(),repository.mindStockLimit()); }
    @Scheduled(cron="0 */5 * * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void priority() {
        if (!ready() || !calendar.isInsideCashSession(clock.instant())) return;
        var stocks=plan().priority();
        if (!stocks.isEmpty()) record("PRIORITY",intraday.runSelected(HistoricalCandleInterval.FIVE_MINUTE,stocks.size(),stocks));
    }
    @Scheduled(cron="30 0,30 * * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void active() {
        if (!ready() || !calendar.isInsideCashSession(clock.instant())) return;
        var stocks=plan().active();
        if (!stocks.isEmpty()) record("ACTIVE",intraday.runSelected(HistoricalCandleInterval.FIFTEEN_MINUTE,stocks.size(),stocks));
    }
    @Scheduled(cron="0 30 18 * * MON-FRI",zone="Asia/Kolkata")
    public synchronized void daily() {
        if (!ready()) return;
        var now=clock.instant().atZone(IST);
        var session=calendar.session(now.toLocalDate());
        if (!session.tradingDay() || now.toInstant().isBefore(session.close().toInstant())) return;
        var stocks=plan().all();
        if (!stocks.isEmpty()) record("DAILY",swing.runSelected(stocks.size(),stocks));
    }
    private void record(String tier,ResearchScanSummary run) {
        log.info("Mind tier={} run={} status={} scanned={} candidates={}",tier,run.id(),run.status(),run.scannedCount(),run.candidateCount());
    }
}
