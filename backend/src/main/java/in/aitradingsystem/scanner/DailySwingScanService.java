package in.aitradingsystem.scanner;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.marketdata.CandleSeriesValidator;
import in.aitradingsystem.marketdata.ExpectedCandleSlot;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataQualityService;
import in.aitradingsystem.marketdata.MarketDataRepository;
import in.aitradingsystem.marketdata.MarketSession;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Daily (ONE_DAY) research scan for {@link TradingStyle#SWING} strategies only.
 *
 * <p>The intraday {@link ResearchScanService} deliberately rejects {@code ONE_DAY} and enforces an
 * intraday candle-freshness window; this service does not touch that path. Instead it determines
 * freshness from the exchange calendar: the latest completed daily bar must match the most recent
 * <em>completed</em> cash session on or before the evaluation cutoff. Everything else — instrument
 * identity, candle-quality gate, strategy-config versioning, point-in-time cutoffs (no lookahead),
 * candidate persistence and per-strategy outcome recording — reuses the existing research pipeline.
 *
 * <p>Outcomes are recorded distinctly per strategy: CANDIDATE, NO_SIGNAL, or NOT_EVALUATED with a
 * specific reason (NO_CANDLES, STALE_DATA, INVALID_CANDLE_SERIES, QUALITY_GATE_REJECTED,
 * INSUFFICIENT_HISTORY). No candidate or paper order is produced when required data is unavailable.
 */
@Service
public class DailySwingScanService {
    public static final String INTERVAL = "ONE_DAY";
    private static final HistoricalCandleInterval DAILY = HistoricalCandleInterval.ONE_DAY;
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int SESSION_LOOKBACK_DAYS = 14;

    private final ResearchScanRepository scans;
    private final MarketDataRepository marketData;
    private final MarketDataQualityService quality;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final StrategyRegistry registry;
    private final StrategyConfigService strategyConfigs;
    private final int maxUniverseSize;
    private final boolean fixtureBypass;

    @Autowired
    public DailySwingScanService(
            ResearchScanRepository scans,
            MarketDataRepository marketData,
            MarketDataQualityService quality,
            MarketSessionCalendar calendar,
            Clock clock,
            StrategyRegistry registry,
            StrategyConfigService strategyConfigs,
            @Value("${app.research.swing-scan.max-universe-size:3500}") int maxUniverseSize) {
        this(scans, marketData, quality, calendar, clock, registry, strategyConfigs, maxUniverseSize, false);
    }

    /** Unit-fixture constructor: quality/config gates may be null and are then skipped. */
    DailySwingScanService(ResearchScanRepository scans, MarketDataRepository marketData,
            MarketDataQualityService quality, MarketSessionCalendar calendar, Clock clock,
            StrategyRegistry registry, StrategyConfigService strategyConfigs, int maxUniverseSize,
            boolean fixtureBypass) {
        if (maxUniverseSize < 1 || maxUniverseSize > 10000) {
            throw new IllegalArgumentException("maxUniverseSize must be between 1 and 10000");
        }
        if (scans == null || marketData == null || calendar == null || clock == null || registry == null) {
            throw new IllegalArgumentException("scans, marketData, calendar, clock and registry are required");
        }
        if (!fixtureBypass && (quality == null || strategyConfigs == null)) {
            throw new IllegalArgumentException("quality and strategy-config gates are required in production");
        }
        this.scans = scans;
        this.marketData = marketData;
        this.quality = quality;
        this.calendar = calendar;
        this.clock = clock;
        this.registry = registry;
        this.strategyConfigs = strategyConfigs;
        this.maxUniverseSize = maxUniverseSize;
        this.fixtureBypass = fixtureBypass;
    }

    /** SWING strategies currently registered, in deterministic descriptor-code order. */
    public List<ScannerStrategy> swingStrategies() {
        return registry.enabledStrategies().stream()
                .filter(s -> s.descriptor().tradingStyle() == TradingStyle.SWING)
                .toList();
    }

    public ResearchScanSummary run(int requestedLimit) {
        return runSelected(requestedLimit,null);
    }

    // Package-private: scheduler reuses the same quality/freshness/strategy gates.
    ResearchScanSummary runSelected(int requestedLimit,List<Instrument> selected) {
        return runWithStrategies(requestedLimit,selected,swingStrategies());
    }

    public List<ScannerStrategy> dailyAnalysisStrategies(){
        return registry.enabledStrategies().stream().filter(s->s.descriptor().tradingStyle()==TradingStyle.SWING
            ||s.descriptor().tradingStyle()==TradingStyle.POSITIONAL).toList();
    }
    /** Shared daily pass, with the same provenance/quality gates for both horizons. */
    ResearchScanSummary runIndependentDaily(int requestedLimit,List<Instrument> selected){
        return runWithStrategies(requestedLimit,selected,dailyAnalysisStrategies());
    }
    private ResearchScanSummary runWithStrategies(int requestedLimit,List<Instrument> selected,List<ScannerStrategy> swing){
        if (requestedLimit < 1 || requestedLimit > maxUniverseSize) {
            throw new IllegalArgumentException("requestedLimit must be between 1 and " + maxUniverseSize);
        }
        UUID runId = UUID.randomUUID();
        String strategySet = swing.stream().map(ScannerStrategy::name).collect(Collectors.joining(","));
        scans.createRun(runId, INTERVAL, requestedLimit, strategySet);

        if (swing.isEmpty()) {
            scans.saveDiagnostic(runId, null, null, "WARN", "NO_SWING_STRATEGIES",
                    "No SWING strategies registered; nothing to scan");
            scans.finishRun(runId, 0, 0);
            return scans.requireRun(runId);
        }

        int requiredCandles = swing.stream().mapToInt(ScannerStrategy::minimumCandles).max().orElse(1);
        int scannedCount = 0;
        int candidateCount = 0;
        int diagnosticCount = 0;
        int staleOrIncompleteCount = 0;
        try {
            Instant evaluatedAt = clock.instant();
            Instant expectedLatestSlot = mostRecentCompletedDailySlot(evaluatedAt);
            List<Instrument> universe = selected == null ? scans.activeCashEquityUniverse(requestedLimit) : List.copyOf(selected);
            if (universe.size() > requestedLimit) throw new IllegalArgumentException("Roster exceeds requested limit");
            for (Instrument instrument : universe) {
                try {
                    InstrumentOutcome outcome = evaluateInstrument(
                            runId, instrument, requiredCandles, evaluatedAt, expectedLatestSlot, swing);
                    candidateCount += outcome.candidates();
                    if (outcome.notFresh()) staleOrIncompleteCount++;
                    scannedCount++;
                } catch (RuntimeException instrumentFailure) {
                    diagnosticCount++;
                    scans.saveDiagnostic(runId, instrument.id(), null, "ERROR", "INSTRUMENT_SCAN_FAILED",
                            "Instrument daily-swing scan failed ("
                                    + instrumentFailure.getClass().getSimpleName()
                                    + "); remaining universe continued");
                }
            }
            if (diagnosticCount > 0) {
                scans.partialRun(runId, scannedCount, candidateCount, "PARTIAL_SCAN",
                        diagnosticCount + " instrument(s) failed during the daily-swing scan");
            } else if (staleOrIncompleteCount > 0) {
                scans.partialRun(runId, scannedCount, candidateCount, "INCOMPLETE_DAILY_COVERAGE",
                        staleOrIncompleteCount + " instrument(s) had missing, stale or insufficient daily history");
            } else {
                scans.finishRun(runId, scannedCount, candidateCount);
            }
        } catch (RuntimeException e) {
            scans.saveDiagnostic(runId, null, null, "ERROR", "SCAN_FAILED",
                    "Daily-swing scan failed before the universe could be completed");
            scans.failRun(runId, scannedCount, candidateCount, "SCAN_FAILED", "Daily-swing scan failed before completion");
        }
        return scans.requireRun(runId);
    }

    private record InstrumentOutcome(int candidates, boolean notFresh) {}

    private InstrumentOutcome evaluateInstrument(UUID runId, Instrument instrument, int requiredCandles,
            Instant evaluatedAt, Instant expectedLatestSlot, List<ScannerStrategy> swing) {
        if(!fixtureBypass && expectedLatestSlot==null){
            recordForAll(runId,instrument.id(),swing,ScannerEngine.NOT_EVALUATED,"COMPLETED_SESSION_UNVERIFIED",null);
            return new InstrumentOutcome(0,true);
        }
        List<MarketCandle> candles = marketData.recentCandles(instrument.id(), INTERVAL, requiredCandles);
        Instant dataCutoffAt = candles.isEmpty() ? null : candles.getLast().candleTime();

        if (candles.isEmpty()) {
            recordForAll(runId, instrument.id(), swing, ScannerEngine.NOT_EVALUATED, "NO_CANDLES", null);
            return new InstrumentOutcome(0, true);
        }

        CandleSeriesValidator.Validation validation = CandleSeriesValidator.validate(candles, evaluatedAt, null);
        if (!validation.valid()) {
            recordForAll(runId, instrument.id(), swing, ScannerEngine.NOT_EVALUATED, validation.reason(), dataCutoffAt);
            return new InstrumentOutcome(0, true);
        }

        // Exchange-session freshness: the latest completed daily bar must match the most recent
        // completed cash session. An older latest bar means a missed session -> STALE_DATA.
        // The official provider's ONE_DAY bar is stamped 00:00 IST; the
        // exchange calendar calls the same session's slot 09:15 IST. Match
        // completed session identity, not the raw intra-day timestamp.
        Instant latest = candles.getLast().candleTime();
        if (expectedLatestSlot != null &&
                (!latest.atZone(IST).toLocalDate().equals(expectedLatestSlot.atZone(IST).toLocalDate())
                || !(latest.atZone(IST).toLocalTime().equals(java.time.LocalTime.MIDNIGHT)
                    || latest.equals(expectedLatestSlot)))) {
            recordForAll(runId, instrument.id(), swing, ScannerEngine.NOT_EVALUATED, "STALE_DATA", dataCutoffAt);
            return new InstrumentOutcome(0, true);
        }

        if (!fixtureBypass && quality != null) {
            // A warm-up window that spans more calendar days than the quality gate may evaluate means
            // the stored history has a large gap. Reject explicitly per instrument instead of letting
            // the quality service throw; the gap stays visible in the diagnostic.
            long spanDays = java.time.Duration.between(candles.getFirst().candleTime(),
                    candles.getLast().candleTime()).toDays() + 1;
            long maxDays = in.aitradingsystem.marketdata.MarketDataQualityService.maximumWindowDays(DAILY);
            if (spanDays > maxDays) {
                scans.saveDiagnostic(runId, instrument.id(), null, "WARN", "QUALITY_WINDOW_EXCEEDED",
                        candles.size() + " daily bars span " + spanDays + " calendar days (limit " + maxDays
                                + "); stored history has a gap of " + largestGapDays(candles) + " days");
                recordForAll(runId, instrument.id(), swing, ScannerEngine.NOT_EVALUATED,
                        "QUALITY_WINDOW_EXCEEDED", dataCutoffAt);
                return new InstrumentOutcome(0, false);
            }
        }

        if (!fixtureBypass && quality != null
                && !quality.eligibleForResearch(quality.evaluateBars(instrument.id(), DAILY, candles))) {
            recordForAll(runId, instrument.id(), swing, ScannerEngine.NOT_EVALUATED, "QUALITY_GATE_REJECTED", dataCutoffAt);
            return new InstrumentOutcome(0, false);
        }

        ScanContext context = new ScanContext(instrument.id(), instrument.tradingSymbol(), instrument.exchange(),
                INTERVAL, evaluatedAt, candles);
        int candidates = 0;
        for (ScannerStrategy strategy : swing) {
            if (candles.size() < strategy.minimumCandles()) {
                scans.saveOutcome(runId, instrument.id(), strategy.name(), ScannerEngine.NOT_EVALUATED,
                        "INSUFFICIENT_HISTORY", dataCutoffAt);
                continue;
            }
            var candidate = strategy.evaluate(context);
            if (candidate.isEmpty()) {
                scans.saveOutcome(runId, instrument.id(), strategy.name(), ScannerEngine.NO_SIGNAL,
                        ScannerEngine.NO_SIGNAL, dataCutoffAt);
                continue;
            }
            ScanCandidate c = candidate.get();
            scans.saveOutcome(runId, instrument.id(), strategy.name(), ScannerEngine.CANDIDATE,
                    ScannerEngine.CANDIDATE, dataCutoffAt);
            Integer configVersion = strategyConfigs == null ? null
                    : java.util.Optional.ofNullable(strategyConfigs.active(strategy.name()))
                            .map(StrategyConfigSnapshot::configVersion).orElse(null);
            if (scans.saveCandidate(runId, c, strategy.descriptor().version(), configVersion,
                    instrument.catalogueVersion(), dataCutoffAt)) {
                candidates++;
            }
        }
        return new InstrumentOutcome(candidates, false);
    }

    static long largestGapDays(List<MarketCandle> candles) {
        long largest = 0;
        for (int i = 1; i < candles.size(); i++) {
            largest = Math.max(largest, java.time.Duration.between(
                    candles.get(i - 1).candleTime(), candles.get(i).candleTime()).toDays());
        }
        return largest;
    }

    private void recordForAll(UUID runId, long instrumentId, List<ScannerStrategy> swing,
            String outcome, String reason, Instant dataCutoffAt) {
        for (ScannerStrategy strategy : swing) {
            scans.saveOutcome(runId, instrumentId, strategy.name(), outcome, reason, dataCutoffAt);
        }
    }

    /**
     * The daily-bar timestamp of the most recent cash session whose close is at or before {@code now}.
     * Returns null if no completed session is found within the bounded lookback (misconfigured calendar).
     */
    Instant mostRecentCompletedDailySlot(Instant now) {
        LocalDate day = now.atZone(IST).toLocalDate();
        for (int offset = 0; offset <= SESSION_LOOKBACK_DAYS; offset++) {
            LocalDate candidate = day.minusDays(offset);
            if (!calendar.isTradingDay(candidate)) continue;
            MarketSession session = calendar.session(candidate);
            if (now.isBefore(session.close().toInstant())) continue; // session not yet completed
            List<ExpectedCandleSlot> slots = calendar.expectedSlots(candidate, DAILY);
            if (!slots.isEmpty()) return slots.get(0).timestamp();
        }
        return null;
    }
}
