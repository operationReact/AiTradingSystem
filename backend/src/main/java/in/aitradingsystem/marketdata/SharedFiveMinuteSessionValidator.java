package in.aitradingsystem.marketdata;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource.Candle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure preparation stage for a future rights-gated shared ingestion path.
 * Does not grant source rights, prove a cross-provider identity, fetch, persist,
 * expose data, or certify research. Caller must independently verify those gates.
 */
final class SharedFiveMinuteSessionValidator {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final HistoricalCandleInterval INTERVAL = HistoricalCandleInterval.FIVE_MINUTE;
    static final String SOURCE = "UPSTOX_SHARED_INTRADAY";
    private SharedFiveMinuteSessionValidator() {}

    static List<MarketCandle> prepare(Instrument instrument, LocalDate date,
            List<ExpectedCandleSlot> expected, List<Candle> sourceRows, Instant fetchedAt) {
        return prepareExactSession(instrument, date, expected, sourceRows, fetchedAt, 75);
    }

    static List<MarketCandle> prepareExactSession(Instrument instrument, LocalDate date,
            List<ExpectedCandleSlot> expected, List<Candle> sourceRows, Instant fetchedAt, int barCount) {
        if (instrument == null || instrument.id() < 1 || !"NSE".equals(instrument.exchange())
                || !"NSE_CM".equals(instrument.exchangeSegment())
                || instrument.tradingSymbol() == null || !instrument.tradingSymbol().endsWith("-EQ")
                || instrument.symbolToken() == null || instrument.symbolToken().isBlank()
                || instrument.catalogueVersion() == null || date == null || fetchedAt == null
                || !date.isBefore(fetchedAt.atZone(INDIA).toLocalDate())) {
            throw rejected("INVALID_INSTRUMENT_OR_UNFINISHED_SESSION");
        }
        if (expected == null || expected.size() != barCount || sourceRows == null || sourceRows.size() != barCount) {
            throw rejected("INCOMPLETE_OR_NONSTANDARD_SESSION");
        }
        var open = date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        var result = new ArrayList<MarketCandle>(barCount);
        for (int j=0;j<barCount;j++) {
            var slot=expected.get(j);
            var row=sourceRows.get(j);
            var at=open.plusSeconds(j*300L);
            if (slot==null || slot.interval()!=INTERVAL || !at.equals(slot.timestamp())
                    || row==null || !at.equals(row.time()) || row.volume()<=0
                    || row.openInterest()<0 || !positive(row.open()) || !positive(row.high())
                    || !positive(row.low()) || !positive(row.close())
                    || row.high().compareTo(row.low())<0
                    || row.open().compareTo(row.low())<0 || row.open().compareTo(row.high())>0
                    || row.close().compareTo(row.low())<0 || row.close().compareTo(row.high())>0) {
                throw rejected("INVALID_OR_MISALIGNED_CANDLE");
            }
            result.add(new MarketCandle(0,instrument.id(),instrument.exchange(),
                    instrument.tradingSymbol(),instrument.symbolToken(),instrument.catalogueVersion(),
                    INTERVAL.name(),at,row.open(),row.high(),row.low(),row.close(),row.volume(),
                    SOURCE,fetchedAt));
        }
        return List.copyOf(result);
    }
    private static boolean positive(BigDecimal value) {
        return value!=null && value.signum()>0;
    }
    private static MarketDataException rejected(String reason) {
        return new MarketDataException("SHARED_INTRADAY_SESSION_REJECTED",reason);
    }
}
