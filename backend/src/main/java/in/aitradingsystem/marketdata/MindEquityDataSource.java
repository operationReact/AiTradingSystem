package in.aitradingsystem.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Provider-neutral normalized market data. No account or order authority. */
public interface MindEquityDataSource {
    record Listing(long instrumentId,String symbol,String exchangeToken,UUID catalogueVersion) {}
    record Roster(Instant publishedAt,Instant checkedAt,String sourceSha256,int eligible,Map<String,Listing> listings) {
        public Roster { listings=Map.copyOf(listings); }
        public int matched(){return listings.size();}
        public int unmatched(){return eligible-matched();}
    }
    record Tick(long instrumentId,String instrumentKey,Instant tradedAt,Instant feedAt,
            Instant receivedAt,BigDecimal price,Long cumulativeVolume) {}
    record Minute(String key,Instant start,BigDecimal open,BigDecimal high,BigDecimal low,BigDecimal close,long volume) {}
    record FeedProgress(String state,int subscriptions,int observed,int fresh,long frames,long rejected,long reconnects) {}
    interface Feed extends AutoCloseable {
        void start();
        FeedProgress progress();
        @Override void close();
    }
    final class RateLimited extends RuntimeException {
        public RateLimited(){super("MARKET_DATA_RATE_LIMITED");}
    }
    BrokerCapabilityRegistry.Broker broker();
    boolean enabled();
    int minuteBatchLimit();
    String candleSource();
    Roster currentRoster();
    Map<String,Listing> verifyRoster(Map<String,Long> requested,Instant now);
    Feed feed(Map<String,Long> keys,Consumer<Tick> sink);
    List<Minute> previousMinutes(List<String> keys,Instant minute);
    List<Minute> recoverMinutes(String key,Instant through,Instant observedAt);
}
