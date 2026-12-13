package in.aitradingsystem.provider.angelone;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.marketdata.BrokerCapabilityRegistry.Broker;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository;
import in.aitradingsystem.marketdata.GoldenSourceRightsRepository.Use;
import in.aitradingsystem.marketdata.HistoricalCandleParser;
import in.aitradingsystem.marketdata.MarketDataException;
import in.aitradingsystem.marketdata.MarketSessionCalendar;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import in.aitradingsystem.scanner.MindLiveCurrentRoster;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded equity fallback using the existing app-owned SmartAPI session. */
@Component
public final class AngelOneMindDataAdapter implements MindEquityDataSource {
    static final int MAX_SYMBOLS = 8;
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter BROKER_TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withZone(INDIA);
    private final AppAngelOneMarketFeedService feed;
    private final HistoricalCandleParser parser;
    private final MindLiveCurrentRoster catalogue;
    private final InstrumentMasterService instruments;
    private final GoldenSourceRightsRepository rights;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final Set<String> approvedKeys;
    private Roster cachedRoster;
    private volatile Instant historyCooldownUntil = Instant.MIN;

    public AngelOneMindDataAdapter(AppAngelOneMarketFeedService feed, HistoricalCandleParser parser,
            MindLiveCurrentRoster catalogue, InstrumentMasterService instruments,
            GoldenSourceRightsRepository rights, MarketSessionCalendar calendar, Clock clock,
            @Value("${MINTTICK_MIND_ANGEL_ONE_KEYS:}") String configuredKeys) {
        this.feed = feed;
        this.parser = parser;
        this.catalogue = catalogue;
        this.instruments = instruments;
        this.rights = rights;
        this.calendar = calendar;
        this.clock = clock;
        var keys = configuredKeys.isBlank() ? List.<String>of()
                : java.util.Arrays.stream(configuredKeys.split(",", -1)).map(String::trim).toList();
        approvedKeys = Set.copyOf(keys);
        if (keys.size() > MAX_SYMBOLS || keys.size() != approvedKeys.size()
                || keys.stream().anyMatch(key -> !key.matches("NSE_EQ\\|IN[A-Z0-9]{10}"))) {
            throw new IllegalArgumentException("Invalid Mind Angel One equity allowlist");
        }
    }

    @Override public Broker broker() { return Broker.ANGEL_ONE; }
    @Override public boolean enabled() { return !approvedKeys.isEmpty() && feed.available(); }
    @Override public int minuteBatchLimit() { return 1; }
    @Override public String candleSource() { return "ANGEL_ONE_FINALIZED_MINUTE_AGGREGATE"; }

    private void requireInference() {
        if (!enabled() || !rights.isPermitted(broker().name(), "live_equity", Use.MODEL_INFERENCE,
                clock.instant())) {
            throw new MarketDataException("MIND_ANGEL_ONE_USE_UNAVAILABLE", "Angel One research use unavailable");
        }
    }

    @Override public synchronized Roster currentRoster() {
        Instant now = clock.instant();
        if (approvedKeys.isEmpty()) return new Roster(null, now, null, 0, Map.of());
        if (cachedRoster != null && !now.isBefore(cachedRoster.checkedAt())
                && now.atZone(INDIA).toLocalDate().equals(cachedRoster.checkedAt().atZone(INDIA).toLocalDate())) {
            return cachedRoster;
        }
        var snapshot = catalogue.snapshot();
        Map<String, Listing> verified = new HashMap<>();
        for (String key : approvedKeys) {
            var row = snapshot.listings().get(key);
            if (row != null) {
                verified.put(key, new Listing(row.instrumentId(), row.symbol(), row.token(), row.catalogueVersion()));
            }
        }
        cachedRoster = new Roster(snapshot.publishedAt(), snapshot.checkedAt(), snapshot.sourceSha256(),
                snapshot.eligible(), verified);
        return cachedRoster;
    }

    @Override public Map<String, Listing> verifyRoster(Map<String, Long> requested, Instant now) {
        if (requested == null || requested.isEmpty() || requested.size() > MAX_SYMBOLS || now == null) {
            throw new IllegalArgumentException("Invalid Angel One fallback roster");
        }
        Map<String, Listing> verified = new HashMap<>();
        requested.forEach((key, id) -> {
            var listing = requireListing(key);
            if (id == null || id != listing.instrumentId()) {
                throw new IllegalArgumentException("Invalid Angel One equity identity");
            }
            verified.put(key, listing);
        });
        return Map.copyOf(verified);
    }

    @Override public Feed feed(Map<String, Long> keys, Consumer<Tick> sink) {
        requireInference();
        Map<Long, String> byId = new HashMap<>();
        List<Instrument> roster = verifyRoster(keys, clock.instant()).entrySet().stream().map(entry -> {
            var instrument = requireActive(entry.getValue());
            byId.put(instrument.id(), entry.getKey());
            return instrument;
        }).toList();
        return new AngelOneMindLiveFeed(feed, roster, Map.copyOf(byId), this::requireInference, clock, sink);
    }

    @Override public List<Minute> previousMinutes(List<String> keys, Instant minute) {
        if (keys == null || keys.size() != minuteBatchLimit()) {
            throw new IllegalArgumentException("Angel One candles require a single equity");
        }
        return read(keys.getFirst(), minute, clock.instant(), false);
    }

    @Override public List<Minute> recoverMinutes(String key, Instant through, Instant observedAt) {
        return read(key, through, observedAt, true);
    }

    private List<Minute> read(String key, Instant through, Instant observedAt, boolean prefix) {
        requireInference();
        var listing = requireListing(key);
        requireActive(listing);
        Instant now = clock.instant();
        if (through == null || observedAt == null || !through.equals(through.truncatedTo(ChronoUnit.MINUTES))
                || observedAt.isAfter(now) || observedAt.isBefore(through.plusSeconds(63))
                || !through.atZone(INDIA).toLocalDate().equals(now.atZone(INDIA).toLocalDate())) {
            throw new IllegalArgumentException("Angel One candle must be completed in the current session");
        }
        var session = calendar.session(through.atZone(INDIA).toLocalDate());
        if (!session.tradingDay() || through.isBefore(session.open().toInstant())
                || through.plusSeconds(60).isAfter(session.close().toInstant())) {
            throw new IllegalArgumentException("Angel One candle is outside the cash session");
        }
        if (now.isBefore(historyCooldownUntil)) throw new RateLimited();
        Instant from = prefix ? session.open().toInstant() : through;
        try {
            var rows = parser.parse(feed.historicalCandles("NSE", listing.exchangeToken(), "ONE_MINUTE",
                    BROKER_TIME.format(from), BROKER_TIME.format(through))).stream()
                    .filter(row -> !row.candleTime().isBefore(from) && !row.candleTime().isAfter(through))
                    .sorted(Comparator.comparing(HistoricalCandleParser.CandleValues::candleTime)).toList();
            long expected = ChronoUnit.MINUTES.between(from, through) + 1;
            if (rows.size() != expected) return List.of();
            for (int i = 0; i < rows.size(); i++) {
                if (!rows.get(i).candleTime().equals(from.plus(i, ChronoUnit.MINUTES))) return List.of();
            }
            requireInference();
            return rows.stream().map(row -> new Minute(key, row.candleTime(), row.open(), row.high(), row.low(),
                    row.close(), row.volume())).toList();
        } catch (AngelOneException error) {
            if (error.kind() == AngelOneException.Kind.RATE_LIMITED) {
                historyCooldownUntil = clock.instant().plusSeconds(60);
                throw new RateLimited();
            }
            throw new MarketDataException(AppAngelOneMarketFeedService.reasonCode(error),
                    "Angel One candle request failed");
        }
    }

    private Listing requireListing(String key) {
        var listing = key == null ? null : currentRoster().listings().get(key);
        if (listing == null) throw new IllegalArgumentException("Unsupported Angel One fallback equity");
        return listing;
    }

    private Instrument requireActive(Listing listing) {
        var instrument = instruments.requireActiveInstrument(listing.instrumentId());
        if (!"NSE".equals(instrument.exchange()) || !"NSE_CM".equals(instrument.exchangeSegment())
                || !listing.exchangeToken().equals(instrument.symbolToken())
                || !listing.symbol().equals(instrument.tradingSymbol())
                || !listing.catalogueVersion().equals(instrument.catalogueVersion())) {
            throw new IllegalArgumentException("Angel One equity catalogue changed");
        }
        return instrument;
    }
}
