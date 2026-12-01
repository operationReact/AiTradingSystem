package in.aitradingsystem.backtest;

import in.aitradingsystem.audit.AuditService;
import in.aitradingsystem.config.RiskProperties;
import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterException;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.CandleSeriesValidator;
import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.MarketDataQualityService;
import in.aitradingsystem.marketdata.MarketDataRepository;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Runs a reproducible, offline simulation over already-persisted candles; never submits broker orders. */
@Service
public class PaperBacktestService {
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    private static final int MAX_RANGE_DAYS = 366;
    private static final int MAX_CANDLES = 20_000;

    private final InstrumentMasterService instruments;
    private final MarketDataRepository marketData;
    private final MarketDataQualityService quality;
    private final BacktestRepository backtests;
    private final BacktestAnalyticsRepository analyticsRepository;
    private final SmaBacktestEngine engine;
    private final RiskProperties risk;
    private final AuditService audit;
    private final Clock clock;
    private final int fastPeriod;
    private final int slowPeriod;
    private final BigDecimal targetRiskReward;
    private final BigDecimal stopBufferPercent;
    private final ScannerBacktestCatalog scanners;
    private final StrategyBacktestEngine strategyEngine;
    private final LocalTime squareOffTime;
    private final OwnerPrivateCandleDataset ownerDataset;

    @Autowired
    public PaperBacktestService(
        InstrumentMasterService instruments,
        MarketDataRepository marketData,
        MarketDataQualityService quality,
        BacktestRepository backtests,
        BacktestAnalyticsRepository analyticsRepository,
        SmaBacktestEngine engine,
        RiskProperties risk,
        AuditService audit,
        Clock clock,
        @Value("${app.strategy.fast-period:5}") int fastPeriod,
        @Value("${app.strategy.slow-period:20}") int slowPeriod,
        @Value("${app.strategy.target-risk-reward:2}") BigDecimal targetRiskReward,
        @Value("${app.strategy.stop-buffer-percent:0.5}") BigDecimal stopBufferPercent,
        ScannerBacktestCatalog scanners,
        StrategyBacktestEngine strategyEngine,
        @Value("${app.backtest.square-off-time:15:15}") String squareOffTime,
        OwnerPrivateCandleDataset ownerDataset
    ) {
        this(instruments, marketData, quality, backtests, analyticsRepository, engine, risk, audit, clock,
                fastPeriod, slowPeriod, targetRiskReward, stopBufferPercent, false,
                scanners, strategyEngine, LocalTime.parse(squareOffTime), ownerDataset);
    }

    /** Unit-fixture constructor: production always injects the market-data quality gate. */
    PaperBacktestService(InstrumentMasterService instruments, MarketDataRepository marketData,
        BacktestRepository backtests, SmaBacktestEngine engine, RiskProperties risk, AuditService audit,
        Clock clock, int fastPeriod, int slowPeriod, BigDecimal targetRiskReward, BigDecimal stopBufferPercent) {
        this(instruments, marketData, null, backtests, null, engine, risk, audit, clock,
                fastPeriod, slowPeriod, targetRiskReward, stopBufferPercent, true,
                null, null, LocalTime.of(15, 15), null);
    }

    private PaperBacktestService(InstrumentMasterService instruments, MarketDataRepository marketData,
        MarketDataQualityService quality, BacktestRepository backtests, BacktestAnalyticsRepository analyticsRepository,
        SmaBacktestEngine engine, RiskProperties risk, AuditService audit, Clock clock, int fastPeriod, int slowPeriod,
        BigDecimal targetRiskReward, BigDecimal stopBufferPercent, boolean fixtureBypass,
        ScannerBacktestCatalog scanners, StrategyBacktestEngine strategyEngine, LocalTime squareOffTime,
        OwnerPrivateCandleDataset ownerDataset) {
        this.instruments = instruments;
        this.marketData = marketData;
        this.quality = quality;
        this.backtests = backtests;
        this.analyticsRepository = analyticsRepository;
        this.engine = engine;
        this.risk = risk;
        this.audit = audit;
        this.clock = clock;
        if (!fixtureBypass && quality == null) throw new IllegalArgumentException("market data quality gate is required");
        if (!fixtureBypass && analyticsRepository == null) throw new IllegalArgumentException("backtest analytics repository is required");
        if (fastPeriod < 2 || slowPeriod <= fastPeriod || slowPeriod > 500) {
            throw new IllegalArgumentException("Strategy periods must satisfy 2 <= fastPeriod < slowPeriod <= 500");
        }
        this.fastPeriod = fastPeriod;
        this.slowPeriod = slowPeriod;
        this.targetRiskReward = targetRiskReward;
        this.stopBufferPercent = stopBufferPercent;
        this.scanners = scanners;
        this.strategyEngine = strategyEngine;
        if (squareOffTime == null) throw new IllegalArgumentException("square-off time is required");
        this.squareOffTime = squareOffTime;
        this.ownerDataset = ownerDataset;
    }

    /**
     * Runs one historical evaluation. A blank strategy code selects the existing SMA path; any other
     * code must be a registered scanner strategy. Unknown codes are rejected explicitly.
     */
    @Transactional
    public PaperBacktestDetail run(PaperBacktestRequest request) {
        validateRequest(request);
        String code = request.strategyCode() == null || request.strategyCode().isBlank()
            ? SmaBacktestEngine.STRATEGY_VERSION : request.strategyCode().trim();
        if (SmaBacktestEngine.STRATEGY_VERSION.equals(code)) {
            return runSma(request);
        }
        return runStrategy(request, code);
    }

    /** Fixed evaluator name recorded for every strategy-specific run. */
    static final String STRATEGY_ENGINE = "STRATEGY_BACKTEST_ENGINE";
    static final String NEWS_STRATEGY_CODE = "NEWS_IMPACT_V1";
    /**
     * Minimum distinct IST sessions before any result can be certified. Preliminary runs below this
     * are persisted with PRELIMINARY_INSUFFICIENT_COVERAGE and are never eligible for automated trading.
     */
    public static final int CERTIFICATION_MIN_SESSIONS = 60;

    private PaperBacktestDetail runStrategy(PaperBacktestRequest request, String code) {
        if (NEWS_STRATEGY_CODE.equals(code)) {
            throw new BacktestException("NEWS_EVALUATOR_NOT_IMPLEMENTED",
                "NEWS_IMPACT_V1 needs the timestamp-aware news-event evaluator, which is not available for historical evaluation");
        }
        if (scanners == null || strategyEngine == null) {
            throw new BacktestException("UNSUPPORTED_STRATEGY", "Strategy evaluator is not configured");
        }
        ScannerBacktestCatalog.Selection selection = scanners.require(code).orElseThrow(() ->
            new BacktestException("UNSUPPORTED_STRATEGY",
                "Strategy code is not registered for historical evaluation: " + code));
        boolean owner = OwnerPrivateCandleDataset.isOwnerDataset(request.dataset());
        if (owner) requireOwnerDataset().validateAvailability(request.interval());
        if (!selection.supportedIntervals().contains(request.interval())) {
            throw new BacktestException("UNSUPPORTED_STRATEGY_INTERVAL",
                "Strategy " + code + " does not support " + request.interval().name());
        }

        Instrument instrument = instruments.requireActiveInstrument(request.instrumentId());
        LocalDate from = request.fromDate();
        LocalDate to = request.toDate();
        Instant fromInclusive = from.atStartOfDay(MARKET_ZONE).toInstant();
        Instant toExclusive = to.plusDays(1).atStartOfDay(MARKET_ZONE).toInstant();
        OwnerPrivateCandleDataset.Loaded ownerLoaded = owner
            ? requireOwnerDataset().load(instrument, request.interval(), from, to) : null;
        List<MarketCandle> candles = owner ? ownerLoaded.candles() : marketData.backtestCandles(
            instrument.id(), request.interval().name(), fromInclusive, toExclusive, MAX_CANDLES + 1);
        if (candles.size() > MAX_CANDLES) {
            throw new BacktestException("TOO_MANY_CANDLES",
                "This backtest window contains more than 20,000 candles; choose a smaller date range or a larger interval");
        }
        if (candles.size() < selection.minimumCandles() + 1) {
            throw new BacktestException("INSUFFICIENT_HISTORY",
                "At least " + (selection.minimumCandles() + 1) + " stored candles are required for " + code);
        }
        CandleSeriesValidator.Validation structural = CandleSeriesValidator.validate(candles, toExclusive, null);
        if (!structural.valid()) {
            throw new BacktestException("INVALID_CANDLE_SERIES",
                "Stored candles failed structural validation: " + structural.reason());
        }
        if (!owner && quality != null && !quality.eligibleForResearch(quality.evaluate(instrument.id(), request.interval(), fromInclusive, toExclusive))) {
            throw new BacktestException("DATA_QUALITY_NOT_ELIGIBLE",
                "Stored candles failed the market-data quality gate for this backtest window");
        }

        BigDecimal capital = request.initialCapital() == null ? risk.defaultCapital() : request.initialCapital();
        StrategyBacktestEngine.ExecutionConfig executionConfig = new StrategyBacktestEngine.ExecutionConfig(
            instrument.tradingSymbol(), instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
            request.interval().name(), capital, risk.riskPerTradePercent(), risk.feeRate(),
            risk.slippageRate(), squareOffTime);
        BacktestEngineResult result = strategyEngine.run(candles, selection.strategy(),
            selection.minimumCandles(), executionConfig, null);
        Instant now = clock.instant();

        // SMA-only fields are absent for scanner strategies: zero periods and null buffer/reward are stored as NULL.
        BacktestRunSummary summary = new BacktestRunSummary(
            UUID.randomUUID(), instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
            instrument.symbolToken(), instrument.catalogueVersion(), request.interval().name(),
            from, to, 0, 0, selection.version(),
            capital, risk.riskPerTradePercent(), risk.feeRate(), risk.slippageRate(),
            null, null, result.candlesEvaluated(), result.tradeCount(),
            result.winningTrades(), result.losingTrades(), result.winRatePercent(), result.grossPnl(),
            result.totalFees(), result.netPnl(), result.finalEquity(), result.totalReturnPercent(),
            result.maxDrawdownPercent(), result.profitFactor(), now);
        backtests.save(summary, result.trades());

        String dataSourceLabel = owner ? OwnerPrivateCandleDataset.SOURCE_OWNER_PRIVATE : "MARKET_CANDLE";
        int sessions = (int) candles.stream()
            .map(c -> c.candleTime().atZone(MARKET_ZONE).toLocalDate()).distinct().count();
        List<String> reasons = new java.util.ArrayList<>();
        if (sessions < CERTIFICATION_MIN_SESSIONS) reasons.add("COVERAGE_BELOW_MINIMUM_SESSIONS");
        reasons.add("OUT_OF_SAMPLE_NOT_EVALUATED");
        reasons.add("WALK_FORWARD_NOT_EVALUATED");
        String certification = sessions < CERTIFICATION_MIN_SESSIONS
            ? "PRELIMINARY_INSUFFICIENT_COVERAGE" : "NOT_CERTIFIED";
        String coverageJson = "{\"sessions\":" + sessions + ",\"candles\":" + candles.size()
            + ",\"firstCandle\":\"" + candles.getFirst().candleTime() + "\""
            + ",\"lastCandle\":\"" + candles.getLast().candleTime() + "\""
            + ",\"minimumSessionsForCertification\":" + CERTIFICATION_MIN_SESSIONS + "}";
        if (owner) {
            // Owner runs record the explicit owner coverage (dataset, complete-session counts, provenance).
            recordOwnerEvidence(summary.id(), code, STRATEGY_ENGINE, squareOffTime.toString(),
                ownerLoaded.coverage(), sessions);
        } else {
            backtests.recordStrategyEvidence(summary.id(), code, STRATEGY_ENGINE, squareOffTime.toString(),
                dataSourceLabel, certification,
                "[" + reasons.stream().map(r -> "\"" + r + "\"").collect(java.util.stream.Collectors.joining(",")) + "]",
                coverageJson);
        }

        if (analyticsRepository != null) {
            BacktestMetricsCalculator.Calculated calculated = BacktestMetricsCalculator.calculate(candles, result.trades(), capital);
            analyticsRepository.save(summary.id(), calculated.analytics(), calculated.equityPoints());
        }
        var auditDetails = new java.util.LinkedHashMap<String, Object>();
        auditDetails.put("strategyCode", code);
        auditDetails.put("instrumentId", instrument.id());
        auditDetails.put("symbol", instrument.tradingSymbol());
        auditDetails.put("interval", request.interval().name());
        auditDetails.put("fromDate", from.toString());
        auditDetails.put("toDate", to.toString());
        auditDetails.put("candlesEvaluated", result.candlesEvaluated());
        auditDetails.put("tradeCount", result.tradeCount());
        auditDetails.put("netPnl", result.netPnl());
        auditDetails.put("totalReturnPercent", result.totalReturnPercent());
        auditDetails.put("maxDrawdownPercent", result.maxDrawdownPercent());
        auditDetails.put("certificationStatus", certification);
        audit.record("PAPER_BACKTEST_COMPLETED", "PAPER_BACKTEST", summary.id().toString(), auditDetails);
        return new PaperBacktestDetail(summary, result.trades());
    }

    private OwnerPrivateCandleDataset requireOwnerDataset() {
        if (ownerDataset == null) {
            throw new BacktestException("DATASET_NOT_AUTHORIZED",
                "The owner-private dataset is not available in this deployment");
        }
        return ownerDataset;
    }

    private static int sessionsOf(List<MarketCandle> candles) {
        return (int) candles.stream().map(c -> c.candleTime().atZone(MARKET_ZONE).toLocalDate()).distinct().count();
    }

    /** Owner-dataset evidence: explicit coverage, provenance and the same certification gate as every run. */
    private void recordOwnerEvidence(UUID runId, String code, String engine, String squareOffTime,
                                     OwnerPrivateCandleDataset.Coverage coverage, int sessions) {
        String certification = sessions < CERTIFICATION_MIN_SESSIONS
            ? "PRELIMINARY_INSUFFICIENT_COVERAGE" : "NOT_CERTIFIED";
        List<String> reasons = new java.util.ArrayList<>();
        if (sessions < CERTIFICATION_MIN_SESSIONS) reasons.add("COVERAGE_BELOW_MINIMUM_SESSIONS");
        reasons.add("OUT_OF_SAMPLE_NOT_EVALUATED");
        reasons.add("WALK_FORWARD_NOT_EVALUATED");
        String coverageJson = "{\"dataset\":\"" + OwnerPrivateCandleDataset.DATASET_OWNER_PRIVATE + "\""
            + ",\"sessions\":" + sessions
            + ",\"sessionsExpected\":" + coverage.sessionsExpected()
            + ",\"sessionsComplete\":" + coverage.sessionsComplete()
            + ",\"expectedSlots\":" + coverage.expectedSlots()
            + ",\"candles\":" + coverage.presentCandles()
            + ",\"missingSlots\":" + coverage.missingSlots()
            + ",\"unexpectedCandles\":" + coverage.unexpectedCandles()
            + ",\"zeroVolumeCandles\":" + coverage.zeroVolumeCandles()
            + ",\"firstCandle\":\"" + coverage.firstCandle() + "\""
            + ",\"lastCandle\":\"" + coverage.lastCandle() + "\""
            + ",\"minimumSessionsForCertification\":" + CERTIFICATION_MIN_SESSIONS + "}";
        backtests.recordStrategyEvidence(runId, code, engine, squareOffTime,
            OwnerPrivateCandleDataset.SOURCE_OWNER_PRIVATE, certification,
            "[" + reasons.stream().map(r -> "\"" + r + "\"").collect(java.util.stream.Collectors.joining(",")) + "]",
            coverageJson);
    }

    private PaperBacktestDetail runSma(PaperBacktestRequest request) {
        Instrument instrument;
        try {
            instrument = instruments.requireActiveInstrument(request.instrumentId());
        } catch (InstrumentMasterException ex) {
            throw ex;
        }

        LocalDate from = request.fromDate();
        LocalDate to = request.toDate();
        Instant fromInclusive = from.atStartOfDay(MARKET_ZONE).toInstant();
        Instant toExclusive = to.plusDays(1).atStartOfDay(MARKET_ZONE).toInstant();
        boolean owner = OwnerPrivateCandleDataset.isOwnerDataset(request.dataset());
        OwnerPrivateCandleDataset.Loaded ownerLoaded = owner
            ? requireOwnerDataset().load(instrument, request.interval(), from, to) : null;
        List<MarketCandle> candles = owner ? ownerLoaded.candles() : marketData.backtestCandles(
            instrument.id(), request.interval().name(), fromInclusive, toExclusive, MAX_CANDLES + 1);
        if (candles.size() > MAX_CANDLES) {
            throw new BacktestException("TOO_MANY_CANDLES",
                "This backtest window contains more than 20,000 candles; choose a smaller date range or a larger interval");
        }
        if (candles.size() < slowPeriod + 2) {
            throw new BacktestException("INSUFFICIENT_HISTORY",
                "At least " + (slowPeriod + 2) + " stored candles are required for the configured strategy");
        }
        CandleSeriesValidator.Validation structural = CandleSeriesValidator.validate(candles, toExclusive, null);
        if (!structural.valid()) {
            throw new BacktestException("INVALID_CANDLE_SERIES",
                "Stored candles failed structural validation: " + structural.reason());
        }
        if (!owner && quality != null && !quality.eligibleForResearch(quality.evaluate(instrument.id(), request.interval(), fromInclusive, toExclusive))) {
            throw new BacktestException("DATA_QUALITY_NOT_ELIGIBLE",
                "Stored candles failed the market-data quality gate for this backtest window");
        }

        BigDecimal capital = request.initialCapital() == null ? risk.defaultCapital() : request.initialCapital();
        SmaBacktestEngine.Config config = new SmaBacktestEngine.Config(
            capital, fastPeriod, slowPeriod, risk.riskPerTradePercent(), risk.feeRate(),
            risk.slippageRate(), stopBufferPercent, targetRiskReward);
        boolean intraday = request.interval() != HistoricalCandleInterval.ONE_DAY;
        BacktestEngineResult result = intraday
            ? engine.runIntraday(candles, config, null, squareOffTime)
            : engine.run(candles, config);
        Instant now = clock.instant();

        BacktestRunSummary summary = new BacktestRunSummary(
            UUID.randomUUID(), instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
            instrument.symbolToken(), instrument.catalogueVersion(), request.interval().name(),
            from, to, fastPeriod, slowPeriod, SmaBacktestEngine.versionForInterval(request.interval().name()),
            capital, risk.riskPerTradePercent(), risk.feeRate(), risk.slippageRate(),
            stopBufferPercent, targetRiskReward, result.candlesEvaluated(), result.tradeCount(),
            result.winningTrades(), result.losingTrades(), result.winRatePercent(), result.grossPnl(),
            result.totalFees(), result.netPnl(), result.finalEquity(), result.totalReturnPercent(),
            result.maxDrawdownPercent(), result.profitFactor(), now);

        backtests.save(summary, result.trades());
        if (owner) {
            recordOwnerEvidence(summary.id(), SmaBacktestEngine.STRATEGY_VERSION,
                intraday ? SmaBacktestEngine.INTRADAY_ENGINE : "SMA_BACKTEST_ENGINE",
                intraday ? squareOffTime.toString() : null, ownerLoaded.coverage(), sessionsOf(candles));
        } else if (intraday) {
            recordSharedSmaIntradayEvidence(backtests, summary.id(), squareOffTime, candles);
        }
        if (analyticsRepository != null) {
            BacktestMetricsCalculator.Calculated calculated = BacktestMetricsCalculator.calculate(candles, result.trades(), capital);
            analyticsRepository.save(summary.id(), calculated.analytics(), calculated.equityPoints());
        }
        audit.record("PAPER_BACKTEST_COMPLETED", "PAPER_BACKTEST", summary.id().toString(), Map.of(
            "instrumentId", instrument.id(),
            "symbol", instrument.tradingSymbol(),
            "interval", request.interval().name(),
            "fromDate", from.toString(),
            "toDate", to.toString(),
            "candlesEvaluated", result.candlesEvaluated(),
            "tradeCount", result.tradeCount(),
            "netPnl", result.netPnl(),
            "totalReturnPercent", result.totalReturnPercent(),
            "maxDrawdownPercent", result.maxDrawdownPercent()
        ));
        return new PaperBacktestDetail(summary, result.trades());
    }

    static void recordSharedSmaIntradayEvidence(BacktestRepository repository, UUID runId,
            LocalTime squareOff, List<MarketCandle> candles) {
        int sessions = sessionsOf(candles);
        // Observed dates are not complete-session proof. Certification remains independent.
        String coverage = "{\"sessions\":" + sessions + ",\"candles\":" + candles.size()
            + ",\"minimumSessionsForCertification\":" + CERTIFICATION_MIN_SESSIONS + "}";
        String status = sessions < CERTIFICATION_MIN_SESSIONS
            ? "PRELIMINARY_INSUFFICIENT_COVERAGE" : "NOT_CERTIFIED";
        repository.recordStrategyEvidence(runId, SmaBacktestEngine.STRATEGY_VERSION,
            SmaBacktestEngine.INTRADAY_ENGINE, squareOff.toString(), "MARKET_CANDLE", status,
            "[\"OUT_OF_SAMPLE_NOT_CERTIFIED\",\"COMPLETE_SESSION_COVERAGE_NOT_ATTESTED\"]", coverage);
    }

    public java.util.Optional<BacktestRepository.RunEvidence> evidence(UUID id) {
        return backtests.evidence(id);
    }

    public PaperBacktestDetail get(UUID id) {
        return backtests.detail(id);
    }

    public List<BacktestRunSummary> recent(int limit) {
        if (limit < 1 || limit > 100) {
            throw new BacktestException("INVALID_LIMIT", "Limit must be between 1 and 100");
        }
        return backtests.recent(limit);
    }

    private void validateRequest(PaperBacktestRequest request) {
        if (request == null) throw new BacktestException("INVALID_REQUEST", "Request body is required");
        if (request.instrumentId() < 1) {
            throw new BacktestException("INVALID_INSTRUMENT_ID", "Instrument ID must be positive");
        }
        if (request.interval() == null) {
            throw new BacktestException("INVALID_INTERVAL", "A supported candle interval is required");
        }
        if (request.fromDate() == null || request.toDate() == null) {
            throw new BacktestException("INVALID_DATE_RANGE", "Both fromDate and toDate are required");
        }
        if (request.fromDate().isAfter(request.toDate())) {
            throw new BacktestException("INVALID_DATE_RANGE", "fromDate must be on or before toDate");
        }
        if (request.toDate().isAfter(LocalDate.now(clock.withZone(MARKET_ZONE)))) {
            throw new BacktestException("FUTURE_DATE_NOT_ALLOWED", "Backtest cannot use future market-data dates");
        }
        long days = ChronoUnit.DAYS.between(request.fromDate(), request.toDate()) + 1;
        if (days > MAX_RANGE_DAYS) {
            throw new BacktestException("DATE_RANGE_TOO_LARGE", "Backtest window is limited to " + MAX_RANGE_DAYS + " calendar days");
        }
        if (request.strategyCode() != null && !request.strategyCode().isBlank()
                && !request.strategyCode().trim().matches("[A-Z][A-Z0-9_]{1,63}")) {
            throw new BacktestException("INVALID_STRATEGY_CODE", "Strategy code must be an uppercase registry code");
        }
        if (!OwnerPrivateCandleDataset.isKnownDataset(request.dataset())) {
            throw new BacktestException("INVALID_DATASET",
                "Dataset must be MARKET_CANDLE or OWNER_PRIVATE_BROKER");
        }
        if (request.initialCapital() != null
                && (request.initialCapital().compareTo(new BigDecimal("10000")) < 0
                    || request.initialCapital().compareTo(new BigDecimal("100000000")) > 0)) {
            throw new BacktestException("INVALID_INITIAL_CAPITAL", "Initial capital must be between 10000 and 100000000");
        }
    }
}
