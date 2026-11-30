package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.instrument.InstrumentMasterException;
import in.aitradingsystem.provider.angelone.AngelOneException;
import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class HistoricalCandleService {
    static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    private static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);
    private static final DateTimeFormatter PROVIDER_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
    private static final Set<String> SUPPORTED_EXCHANGES = Set.of("NSE", "NFO", "BSE", "BFO", "MCX");

    private final InstrumentMasterService instruments;
    private final MarketDataProvider provider;
    private final HistoricalCandleParser parser;
    private final MarketDataRepository repository;
    private final int maxRangeDays;
    private final int maxChunksPerRun;

    public HistoricalCandleService(InstrumentMasterService instruments, MarketDataProvider provider,
                                   HistoricalCandleParser parser, MarketDataRepository repository,
                                   @Value("${app.market-data.max-range-days:366}") int maxRangeDays,
                                   @Value("${app.market-data.max-chunks-per-run:5}") int maxChunksPerRun) {
        this.instruments = instruments;
        this.provider = provider;
        this.parser = parser;
        this.repository = repository;
        if (maxRangeDays < 1 || maxRangeDays > 3_660) {
            throw new IllegalArgumentException("Market data maximum range must be between 1 and 3660 days");
        }
        if (maxChunksPerRun < 1 || maxChunksPerRun > 10) {
            throw new IllegalArgumentException("Market data chunk limit must be between 1 and 10");
        }
        this.maxRangeDays = maxRangeDays;
        this.maxChunksPerRun = maxChunksPerRun;
    }

    /** Optional, read-only preview source. When absent the configured backfill provider is used. */
    private DailyPreviewSource dailyPreviewSource;

    @Autowired(required = false)
    void setDailyPreviewSource(DailyPreviewSource dailyPreviewSource) {
        this.dailyPreviewSource = dailyPreviewSource;
    }

    @PostConstruct
    void recoverInterruptedRuns() {
        repository.recoverInterruptedRuns();
    }

    public CandleBackfillRun start(long instrumentId, HistoricalCandleInterval interval,
                                   LocalDate fromDate, LocalDate toDate) {
        return startWithProvider(instrumentId, interval, fromDate, toDate, provider);
    }

    /**
     * Fetches a bounded daily sample through the configured provider without creating a run or writing
     * any candle rows. This is a provider/response-shape probe, not a data-coverage or corporate-action
     * certification.
     */
    public DailyCandlePreview previewDaily(long instrumentId, LocalDate fromDate, LocalDate toDate) {
        validateRange(fromDate, toDate);
        long days = ChronoUnit.DAYS.between(fromDate, toDate) + 1;
        if (days > 10) {
            throw new MarketDataException("PREVIEW_RANGE_TOO_LARGE",
                    "A non-persisting daily preview is limited to 10 calendar days");
        }
        Instrument instrument = instruments.requireActiveInstrument(instrumentId);
        if (!"NSE".equals(instrument.exchange())
                || instrument.tradingSymbol() == null
                || !instrument.tradingSymbol().endsWith("-EQ")) {
            throw new MarketDataException("PREVIEW_NSE_EQUITY_ONLY",
                    "Daily preview currently supports active NSE cash-equity instruments only");
        }

        String from = providerTimestamp(HistoricalCandleInterval.ONE_DAY, fromDate, true);
        String to = providerTimestamp(HistoricalCandleInterval.ONE_DAY, toDate, false);
        DailyPreviewSource source = dailyPreviewSource;
        List<HistoricalCandleParser.CandleValues> values = source != null
                ? source.dailyCandles(instrument.exchange(), instrument.symbolToken(), from, to)
                : provider.historicalCandles(instrument.exchange(), instrument.symbolToken(),
                        HistoricalCandleInterval.ONE_DAY.name(), from, to);
        String sourceName = source != null ? source.source() : provider.source();
        if (values == null) {
            throw new MarketDataException("INVALID_PROVIDER_RESPONSE",
                    "The market-data provider returned no candle collection");
        }
        validateTimestamps(values, fromDate, toDate);
        Instant previous = null;
        for (HistoricalCandleParser.CandleValues value : values) {
            if (previous != null && !value.candleTime().isAfter(previous)) {
                throw new MarketDataException("CANDLE_NOT_CHRONOLOGICAL",
                        "The provider returned daily candles out of chronological order");
            }
            previous = value.candleTime();
        }
        List<DailyCandlePreview.Candle> candles = values.stream()
                .map(value -> new DailyCandlePreview.Candle(value.candleTime(), value.open(), value.high(),
                        value.low(), value.close(), value.volume()))
                .toList();
        return new DailyCandlePreview(instrument.id(), instrument.exchange(), instrument.tradingSymbol(),
                HistoricalCandleInterval.ONE_DAY.name(), fromDate, toDate, sourceName, false,
                candles.size(), candles.isEmpty() ? "NO_CANDLES" : "STRUCTURALLY_VALID", candles);
    }

    /** Owner-only adapter selection; the public backfill API always uses the default provider. */
    public CandleBackfillRun startWithProvider(long instrumentId, HistoricalCandleInterval interval,
                                               LocalDate fromDate, LocalDate toDate,
                                               MarketDataProvider sourceProvider) {
        if (sourceProvider == null) throw new IllegalArgumentException("A source provider is required");
        validateRange(fromDate, toDate);
        if (interval == null) throw new MarketDataException("INVALID_INTERVAL", "A supported candle interval is required");
        Instrument instrument = instruments.requireActiveInstrument(instrumentId);
        if (!SUPPORTED_EXCHANGES.contains(instrument.exchange())) {
            throw new MarketDataException("EXCHANGE_NOT_SUPPORTED",
                    "Historical candles are currently supported only for NSE, NFO, BSE, BFO and MCX");
        }
        CandleBackfillRun run = repository.createRun(UUID.randomUUID(), instrument.id(), instrument.exchange(),
                instrument.tradingSymbol(), instrument.symbolToken(), instrument.catalogueVersion(),
                interval.name(), fromDate, toDate);
        process(run.id(), sourceProvider);
        return repository.requireRun(run.id());
    }

    public CandleBackfillRun resume(UUID id) {
        repository.claimForResume(id);
        process(id, provider);
        return repository.requireRun(id);
    }

    private void process(UUID runId, MarketDataProvider activeProvider) {
        CandleBackfillRun run = repository.requireRun(runId);
        int chunks = 0;
        while (!run.nextFromDate().isAfter(run.toDate()) && chunks < maxChunksPerRun) {
            LocalDate chunkFrom = run.nextFromDate();
            HistoricalCandleInterval interval = runInterval(run);
            LocalDate chunkTo = chunkFrom.plusDays(interval.maxDaysPerRequest() - 1L);
            if (chunkTo.isAfter(run.toDate())) chunkTo = run.toDate();
            try {
                String from = providerTimestamp(interval, chunkFrom, true);
                String to = providerTimestamp(interval, chunkTo, false);
                List<HistoricalCandleParser.CandleValues> values = activeProvider.historicalCandles(
                        run.exchange(), run.symbolToken(), run.interval(), from, to);
                validateTimestamps(values, chunkFrom, chunkTo);
                Instant fetchedAt = Instant.now();
                CandleBackfillRun chunkRun = run;
                List<MarketCandle> bars = values.stream().map(value -> new MarketCandle(
                        0, chunkRun.instrumentId(), chunkRun.exchange(), chunkRun.tradingSymbol(), chunkRun.symbolToken(),
                        chunkRun.catalogueVersion(), chunkRun.interval(), value.candleTime(), value.open(), value.high(),
                        value.low(), value.close(), value.volume(), activeProvider.source(), fetchedAt)).toList();
                repository.persistChunk(run.id(), chunkFrom, chunkTo, chunkTo.plusDays(1), bars);
            } catch (RuntimeException ex) {
                repository.recordChunkFailure(run.id(), chunkFrom, chunkTo, errorCode(ex), errorMessage(ex));
                return;
            }
            chunks++;
            run = repository.requireRun(runId);
        }
        repository.finishRun(runId, run.nextFromDate().isAfter(run.toDate()));
    }

    private HistoricalCandleInterval runInterval(CandleBackfillRun run) {
        try {
            return HistoricalCandleInterval.valueOf(run.interval());
        } catch (IllegalArgumentException ex) {
            throw new MarketDataException("INVALID_INTERVAL", "Backfill contains an unsupported interval");
        }
    }

    /**
     * SmartAPI daily bars are timestamped at local midnight. Request a full
     * market-local calendar day so the first daily bar is not excluded by a
     * 09:15 start bound. Intraday intervals retain exchange-session bounds.
     */
    static String providerTimestamp(HistoricalCandleInterval interval, LocalDate date, boolean start) {
        LocalTime time = interval == HistoricalCandleInterval.ONE_DAY
                ? (start ? LocalTime.MIDNIGHT : LocalTime.of(23, 59))
                : (start ? MARKET_OPEN : MARKET_CLOSE);
        return LocalDateTime.of(date, time).format(PROVIDER_DATE);
    }

    private void validateTimestamps(List<HistoricalCandleParser.CandleValues> candles,
                                    LocalDate from, LocalDate to) {
        for (HistoricalCandleParser.CandleValues candle : candles) {
            LocalDate date = candle.candleTime().atZone(MARKET_ZONE).toLocalDate();
            if (date.isBefore(from) || date.isAfter(to)) {
                throw new MarketDataException("CANDLE_OUTSIDE_REQUEST",
                        "Provider returned a candle outside the requested date window");
            }
        }
    }

    public CandlePage query(long instrumentId, HistoricalCandleInterval interval, LocalDate fromDate,
                            LocalDate toDate, int page, int size) {
        validateRange(fromDate, toDate);
        if (instrumentId < 1) throw new MarketDataException("INVALID_INSTRUMENT_ID", "Instrument ID must be positive");
        if (interval == null) throw new MarketDataException("INVALID_INTERVAL", "A supported candle interval is required");
        if (page < 0 || page > 1_000_000) throw new MarketDataException("INVALID_PAGE", "Page must be between 0 and 1000000");
        if (size < 1 || size > 500) throw new MarketDataException("INVALID_PAGE_SIZE", "Page size must be between 1 and 500");
        String exchange;
        String symbolToken;
        try {
            Instrument instrument = instruments.requireActiveInstrument(instrumentId);
            exchange = instrument.exchange();
            symbolToken = instrument.symbolToken();
        } catch (InstrumentMasterException ex) {
            MarketDataRepository.InstrumentIdentity identity = repository.findHistoricalInstrumentIdentity(instrumentId);
            if (identity == null) throw ex;
            exchange = identity.exchange();
            symbolToken = identity.symbolToken();
        }
        Instant from = fromDate.atStartOfDay(MARKET_ZONE).toInstant();
        Instant toExclusive = toDate.plusDays(1).atStartOfDay(MARKET_ZONE).toInstant();
        return repository.candles(exchange, symbolToken, interval.name(), from, toExclusive, page, size);
    }

    public CandleBackfillRun getRun(UUID id) {
        return repository.requireRun(id);
    }

    public List<CandleBackfillRun> recentRuns(int limit) {
        if (limit < 1 || limit > 50) throw new MarketDataException("INVALID_LIMIT", "Limit must be between 1 and 50");
        return repository.recentRuns(limit);
    }

    private void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) throw new MarketDataException("INVALID_DATE_RANGE", "Both fromDate and toDate are required");
        if (from.isAfter(to)) throw new MarketDataException("INVALID_DATE_RANGE", "fromDate must be on or before toDate");
        if (to.isAfter(LocalDate.now(MARKET_ZONE))) {
            throw new MarketDataException("FUTURE_DATE_NOT_ALLOWED", "Historical market data cannot be requested for a future date");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days > maxRangeDays) {
            throw new MarketDataException("DATE_RANGE_TOO_LARGE",
                    "Date range is limited to " + maxRangeDays + " calendar days per backfill request");
        }
    }

    private String errorCode(RuntimeException ex) {
        if (ex instanceof MarketDataException marketData) return marketData.code();
        if (ex instanceof AngelOneException angel) return angel.code();
        return "BACKFILL_FAILED";
    }

    private String errorMessage(RuntimeException ex) {
        if (ex instanceof MarketDataException || ex instanceof AngelOneException) return bounded(ex.getMessage(), 500);
        return "Backfill failed unexpectedly; the previous checkpoint remains available for resume";
    }

    private static String bounded(String value, int max) {
        if (value == null) return "Backfill failed";
        String clean = value.replaceAll("[\\r\\n\\t]", " ").trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
