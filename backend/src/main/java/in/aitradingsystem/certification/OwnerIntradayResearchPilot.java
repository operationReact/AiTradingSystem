package in.aitradingsystem.certification;

import in.aitradingsystem.backtest.BacktestException;
import in.aitradingsystem.backtest.OwnerPrivateCandleDataset;
import in.aitradingsystem.backtest.PaperBacktestService;
import in.aitradingsystem.backtest.SmaBacktestEngine;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.mind.MindPaperCycleService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Explicit opt-in owner-private PAPER research pilot. Reuses the existing offline
 * job and evidence pipeline. No broker orders, dispatch permission, certification
 * decision, acceptance receipt, or owner API authentication changes.
 *
 * One canonical instrument avoids competing registry dispositions from different
 * instruments. Only previously attested exact strategy-code mappings are eligible.
 */
@Component
@ConditionalOnProperty(name="minttick.certification.pilot.enabled",havingValue="true")
public final class OwnerIntradayResearchPilot {
    private static final Logger LOG=LoggerFactory.getLogger(OwnerIntradayResearchPilot.class);
    private static final HistoricalCandleInterval INTERVAL=HistoricalCandleInterval.FIVE_MINUTE;
    private static final String POLICY="p00-03.v1";
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static final String SYMBOL="RELIANCE-EQ";
    private static final List<String> CODES=List.of(SmaBacktestEngine.STRATEGY_VERSION,
        MindPaperCycleService.ORB_STRATEGY_CODE,MindPaperCycleService.RSI_REVERSAL_STRATEGY_CODE);

    private final InstrumentMasterService instruments;
    private final MarketSessionCalendar calendar;
    private final OwnerPrivateCandleDataset dataset;
    private final IntradayStrategyEligibilityRepository eligibility;
    private final CertificationJobService jobs;
    private final Clock clock;
    private final String owner;
    private final String mode;
    private final String from;
    private final String through;

    public OwnerIntradayResearchPilot(InstrumentMasterService instruments,MarketSessionCalendar calendar,
            OwnerPrivateCandleDataset dataset,IntradayStrategyEligibilityRepository eligibility,
            CertificationJobService jobs,Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String owner,
            @Value("${TRADING_MODE:}") String mode,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_FROM:}") String from,
            @Value("${OWNER_PRIVATE_INTRADAY_HISTORY_THROUGH:}") String through) {
        this.instruments=instruments; this.calendar=calendar; this.dataset=dataset;
        this.eligibility=eligibility; this.jobs=jobs; this.clock=clock;
        this.owner=owner; this.mode=mode; this.from=from; this.through=through;
    }

    @Scheduled(fixedDelayString="${minttick.certification.pilot.poll-ms:120000}",
        initialDelayString="${minttick.certification.pilot.poll-ms:120000}")
    public synchronized void tick() {
        if(!"PAPER".equals(mode)||owner==null||owner.isBlank()||!dataset.bound()
                ||from==null||from.isBlank()||through==null||through.isBlank()) return;
        LocalDate start,limit;
        try {
            start=LocalDate.parse(from);
            limit=LocalDate.parse(through);
        } catch(java.time.DateTimeException invalid) {
            LOG.warn("Owner research pilot: invalid configured date range");
            return;
        }
        if(limit.isBefore(start)||!limit.isBefore(LocalDate.now(clock.withZone(IST)))
                ||ChronoUnit.DAYS.between(start,limit)>=366) return;
        var instrument=instruments.activeInstrumentBySymbol("NSE",SYMBOL).orElse(null);
        if(instrument==null||!"NSE".equals(instrument.exchange())
                ||!SYMBOL.equals(instrument.tradingSymbol())) return;

        var dates=calendar.expectedSessionDates(start,limit,INTERVAL);
        int minimum=PaperBacktestService.CERTIFICATION_MIN_SESSIONS;
        if(dates.size()<minimum) return;
        // Freeze the first calendar-defined 60 sessions; do not cherry-pick successful days.
        LocalDate end=dates.get(minimum-1);
        String key="owner-research-pilot-v1:"+UUID.nameUUIDFromBytes(
            (owner+"|"+instrument.id()+"|"+start+"|"+end+"|"+POLICY)
                .getBytes(StandardCharsets.UTF_8));
        var refs=CODES.stream()
            .map(code->new CertificationJobService.StrategyRef(ExecutionEligibilityRules.registryIdFor(code),code))
            .filter(ref->ref.strategyId()!=null)
            .filter(ref->eligibility.find(ref.strategyId()).map(row->row.intradayInScope()
                &&"READY".equals(row.dataReadiness())&&"NOT_CERTIFIED".equals(row.certificationStatus())
                &&"PENDING".equals(row.evaluationStatus())).orElse(false))
            .toList();
        // Resume an existing pilot job even after some of its rows have been evaluated.
        var existing=jobs.findJobByIdempotencyKey(key);
        if(existing.isPresent()) {
            jobs.processPending(existing.get());
            return;
        }
        if(refs.isEmpty()) return;
        try {
            var loaded=dataset.load(instrument,INTERVAL,start,end);
            if(loaded.coverage().sessionsComplete()!=minimum
                    ||loaded.coverage().sessionsExpected()!=minimum) return;
        } catch(BacktestException notReady) {
            // Existing strict owner-scoped loader enforces exact slots and positive volume.
            // Incomplete data does not create a job or fabricate a failed evaluation.
            return;
        }
        UUID id=jobs.createJob(key,POLICY,OwnerPrivateCandleDataset.DATASET_OWNER_PRIVATE,
            INTERVAL.name(),instrument.id(),start,end,1,refs);
        jobs.processPending(id);
    }
}
