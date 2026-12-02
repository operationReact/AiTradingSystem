package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/**
 * Explicit, bounded ONE_DAY ingestion through the owner-only SSM app session.
 * This is separate from the env-credential default provider and remains admin-only at the API.
 */
@Service
public class OwnerDailyCandleBackfillService {
    private static final int MAX_CALENDAR_DAYS = 10;

    private final InstrumentMasterService instruments;
    private final HistoricalCandleService historical;
    private final AppAngelOneMarketFeedService appFeed;
    private final HistoricalCandleParser parser;

    public OwnerDailyCandleBackfillService(InstrumentMasterService instruments,
            HistoricalCandleService historical, AppAngelOneMarketFeedService appFeed,
            HistoricalCandleParser parser) {
        this.instruments = instruments;
        this.historical = historical;
        this.appFeed = appFeed;
        this.parser = parser;
    }

    public CandleBackfillRun start(long instrumentId, LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new MarketDataException("INVALID_DATE_RANGE",
                    "fromDate and toDate are required and fromDate must be on or before toDate");
        }
        long days = ChronoUnit.DAYS.between(fromDate, toDate) + 1;
        if (days > MAX_CALENDAR_DAYS) {
            throw new MarketDataException("DATE_RANGE_TOO_LARGE",
                    "Owner ONE_DAY backfill is limited to 10 calendar days per request");
        }
        if (!appFeed.available()) {
            throw new MarketDataException("PROVIDER_NOT_CONFIGURED",
                    "Owner application market feed is not configured");
        }

        Instrument instrument = instruments.requireActiveInstrument(instrumentId);
        if (!"NSE".equals(instrument.exchange()) || instrument.tradingSymbol() == null
                || !(instrument.tradingSymbol().endsWith("-EQ")
                || instrument.tradingSymbol().endsWith("-BE"))) {
            throw new MarketDataException("PREVIEW_NSE_EQUITY_ONLY",
                    "Owner ONE_DAY backfill currently supports active NSE EQ and BE stock series only");
        }

        MarketDataProvider source = new OwnerAngelOneHistoricalProvider(appFeed, parser);
        return historical.startWithProvider(instrumentId, HistoricalCandleInterval.ONE_DAY,
                fromDate, toDate, source);
    }
}
