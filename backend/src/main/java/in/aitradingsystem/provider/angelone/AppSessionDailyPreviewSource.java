package in.aitradingsystem.provider.angelone;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.marketdata.DailyPreviewSource;
import in.aitradingsystem.marketdata.HistoricalCandleParser;
import in.aitradingsystem.marketdata.MarketDataException;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Preview adapter over the existing application-owned SmartAPI data session
 * (AppAngelOneMarketFeedService). It uses the reserved internal identity, the owner-gated SSM
 * parameters and the shared historical rate limiter. It exposes no customer identity, token or payload.
 */
@Component
public class AppSessionDailyPreviewSource implements DailyPreviewSource {
    static final String SOURCE = "ANGEL_ONE_APP_SESSION";

    private final AppAngelOneMarketFeedService feed;
    private final HistoricalCandleParser parser;

    public AppSessionDailyPreviewSource(AppAngelOneMarketFeedService feed, HistoricalCandleParser parser) {
        this.feed = feed;
        this.parser = parser;
    }

    @Override
    public String source() {
        return SOURCE;
    }

    @Override
    public List<HistoricalCandleParser.CandleValues> dailyCandles(String exchange, String symbolToken,
            String fromTimestamp, String toTimestamp) {
        JsonNode rows = feed.historicalCandles(exchange, symbolToken, "ONE_DAY", fromTimestamp, toTimestamp);
        if (rows == null || !rows.isArray()) {
            throw new MarketDataException("INVALID_PROVIDER_RESPONSE",
                    "The application market session returned no candle collection");
        }
        return parser.parse(rows);
    }
}
