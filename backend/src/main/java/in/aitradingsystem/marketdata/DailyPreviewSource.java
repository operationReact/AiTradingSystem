package in.aitradingsystem.marketdata;

import java.util.List;

/**
 * Read-only source for the bounded, non-persisting daily-candle preview. Implementations must use
 * only server-side, application-owned broker sessions and must never return credentials or raw
 * provider payloads. Preview results are never written to market_candle.
 */
public interface DailyPreviewSource {

    /** Stable source identifier reported to operators, for example ANGEL_ONE_APP_SESSION. */
    String source();

    /** Daily candles for one NSE cash-equity token in the provider's "yyyy-MM-dd HH:mm" window. */
    List<HistoricalCandleParser.CandleValues> dailyCandles(String exchange, String symbolToken,
            String fromTimestamp, String toTimestamp);
}
