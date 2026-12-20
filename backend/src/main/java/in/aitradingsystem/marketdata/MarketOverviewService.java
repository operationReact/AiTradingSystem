package in.aitradingsystem.marketdata;

import in.aitradingsystem.provider.angelone.AngelOneQuoteDetailParser;
import in.aitradingsystem.provider.angelone.AngelOneException;
import in.aitradingsystem.provider.angelone.AppAngelOneMarketFeedService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Deterministic Markets overview computed from one application-session FULL bulk quote per batch of
 * at most 50 NSE tokens. Breadth, movers and sector averages cover only the Nifty 50 universe and say so;
 * no value is estimated, and a missing symbol is counted as unavailable rather than filled in.
 */
@Service
public class MarketOverviewService {
    static final String UNIVERSE_CODE = "NIFTY50";
    static final String SOURCE = "ANGEL_ONE_SMARTAPI_FULL_BULK";
    static final String BREADTH_SCOPE = "NIFTY50_CONSTITUENTS";
    static final int PROVIDER_BATCH = 50;
    static final int LIST_LIMIT = 5;
    static final BigDecimal MOMENTUM_PCT = new BigDecimal("2.00");
    static final BigDecimal GAP_UP_PCT = new BigDecimal("1.00");
    static final Duration CACHE_TTL = Duration.ofSeconds(30);
    // Exchange timestamps older than this are not current screening evidence.
    static final Duration LIVE_QUOTE_MAX_AGE = Duration.ofMinutes(2);
    static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    static final String INDEX_LIVE = "LIVE";
    static final String INDEX_STALE = "STALE";
    static final String INDEX_LAST_CLOSE = "LAST_CLOSE";

    static final String STORED_SOURCE = "STORED_LAST_OVERVIEW";

    private final MarketOverviewRepository repository;
    private final AppAngelOneMarketFeedService feed;
    private final MarketSessionCalendar calendar;
    private final Clock clock;
    private final MarketOverviewSnapshotStore store;
    private Overview cached;
    private MarketIndexDailyCloseCache dailyCloseCache;

    @org.springframework.beans.factory.annotation.Autowired
    void setDailyCloseCache(MarketIndexDailyCloseCache cache) { this.dailyCloseCache=cache; }

    /** Optional second display source for index values (owner's Upstox session). */
    public interface IndexDisplaySource { List<IndexRow> current(); }
    private List<IndexDisplaySource> indexDisplaySources = List.of();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setIndexDisplaySources(List<IndexDisplaySource> sources) { this.indexDisplaySources = List.copyOf(sources); }

    /** Snapshot rows must refer to the most recently started trading session, not just any trading day. */
    private MarketSession latestStartedSession(Instant now) {
        LocalDate date = now.atZone(MARKET_ZONE).toLocalDate();
        for (int i = 0; i < 15; i++) {
            MarketSession session = calendar.session(date.minusDays(i));
            if (session != null && session.tradingDay() && !now.isBefore(session.open().toInstant())) return session;
        }
        return null;
    }

    private boolean currentSessionTime(Instant at, MarketSession session) {
        return at != null && session != null && !at.isBefore(session.open().toInstant())
            && !at.isAfter(session.close().toInstant()) && !at.isAfter(clock.instant());
    }

    private IndexRow classifyIndex(IndexRow row, MarketSession session, Instant now, boolean stored) {
        String freshness = INDEX_STALE;
        if (currentSessionTime(row.exchangeAt(), session)) {
            if (now.isBefore(session.close().toInstant())) {
                if (!stored && !INDEX_STALE.equals(row.freshness()) && Duration.between(row.exchangeAt(), now).compareTo(LIVE_QUOTE_MAX_AGE) <= 0)
                    freshness = INDEX_LIVE;
            } else if (Duration.between(row.exchangeAt(), session.close().toInstant()).compareTo(LIVE_QUOTE_MAX_AGE) <= 0) {
                freshness = INDEX_LAST_CLOSE;
            }
        }
        return new IndexRow(row.indexCode(),row.displayName(),row.ltp(),row.previousClose(),row.changePct(),
            row.open(),row.high(),row.low(),row.volume(),row.exchangeAt(),freshness,row.source());
    }

    public MarketOverviewService(MarketOverviewRepository repository, AppAngelOneMarketFeedService feed,
            MarketSessionCalendar calendar, Clock clock, MarketOverviewSnapshotStore store) {
        this.repository = repository;
        this.feed = feed;
        this.calendar = calendar;
        this.clock = clock;
        this.store = store;
    }

    /** Whether the cash market is open now, and if so when today's session opened. */
    record IndexSession(boolean insideCashSession, Instant sessionOpen) {
        static final IndexSession CLOSED = new IndexSession(false, null);
    }

    public record Mover(String tradingSymbol, String companyName, String sector, BigDecimal ltp,
                        BigDecimal previousClose, BigDecimal changePct, BigDecimal gapPct, Instant exchangeAt,
                        BigDecimal week52High) {}

    /**
     * A deterministic rule-screen hit from verified quotes. {@code signal} is BREAKOUT (last traded at or
     * above the 52-week high), MOMENTUM (change at least {@link #MOMENTUM_PCT}) or GAP_UP (open gap at least
     * {@link #GAP_UP_PCT}). These are screen results, not recommendations.
     */
    public record Idea(String tradingSymbol, String companyName, BigDecimal ltp, BigDecimal changePct,
                       BigDecimal gapPct, String signal, Instant exchangeAt) {}

    public record Breadth(int advancers, int decliners, int unchanged, int total) {}

    public record SectorSummary(String sector, int members, int advancers, int decliners,
                                BigDecimal avgChangePct) {}

    /**
     * {@code freshness} is LIVE when the exchange timestamp is in today's cash session, STALE when the
     * market is open but the last exchange timestamp predates it, and LAST_CLOSE outside the session.
     */
    public record IndexRow(String indexCode, String displayName, BigDecimal ltp, BigDecimal previousClose,
                           BigDecimal changePct, BigDecimal open, BigDecimal high, BigDecimal low,
                           long volume, Instant exchangeAt, String freshness, String source) {
        public IndexRow(String indexCode,String displayName,BigDecimal ltp,BigDecimal previousClose,
                BigDecimal changePct,BigDecimal open,BigDecimal high,BigDecimal low,long volume,
                Instant exchangeAt,String freshness) {
            this(indexCode,displayName,ltp,previousClose,changePct,open,high,low,volume,exchangeAt,freshness,SOURCE);
        }
    }

    public record Universe(String code, LocalDate sourceAsOf, int members, int resolved, int returned) {}

    public record Overview(Instant generatedAt, String source, String breadthScope, Instant exchangeAsOf,
                           Universe universe, Breadth breadth, List<Mover> gainers, List<Mover> losers,
                           List<Mover> gapUp, List<Mover> gapDown, List<SectorSummary> sectors,
                           List<IndexRow> indices, List<Idea> ideas) {}

    @org.springframework.scheduling.annotation.Scheduled(initialDelayString="20000",fixedDelayString="30000")
    public void refreshInBackground(){
        try { overview(); } catch(RuntimeException unavailable) { /* next bounded refresh retries */ }
    }

    /** Cached for {@link #CACHE_TTL} so repeated page loads share one provider request per batch. */
    public synchronized Overview overview() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(cached.generatedAt().plus(CACHE_TTL))) return cached;
        try {
            cached = retainMissingVerifiedIndices(computeLive());
            MarketSession latest = latestStartedSession(clock.instant());
            cached = withIndices(cached, cached.indices().stream().map(i -> classifyIndex(i, latest, clock.instant(), false)).toList());
        } catch (RuntimeException ex) {
            Optional<Overview> stored = storedOverview();
            if (stored.isPresent()) return stored.get();
            throw ex;
        }
        saveQuietly(cached);
        return cached;
    }

    /** The last overview persisted from a verified live computation, labelled as stored; empty if none exists. */
    public Optional<Overview> storedOverview() {
        Optional<Overview> stored;
        try {
            stored = store.load();
        } catch (DataAccessException | IllegalStateException ex) {
            // A missing migration or unreadable stored payload is not valid market evidence.
            return Optional.empty();
        }
        // Cached provider FULL rows with a timestamp outside an official cash
        // session are not verified last trades (e.g. the broker may stamp a
        // holiday quote with today's fetch date). Fail closed, never relabel
        // such a row as a completed exchange session.
        return stored.filter(snapshot -> SOURCE.equals(snapshot.source())
                && (verifiedSessionTime(snapshot.exchangeAsOf()) || (snapshot.breadth().total()==0 &&
                snapshot.indices().stream().anyMatch(i->verifiedSessionTime(i.exchangeAt())))))
            // A newer verified constituent must never legitimize an older invalid
            // index row which happened to be included in the same snapshot.
            .map(snapshot -> withIndices(snapshot, snapshot.indices().stream()
                .filter(index -> verifiedSessionTime(index.exchangeAt()))
                // Legacy snapshots predate the per-index source field. The parent
                // snapshot source and row's actual exchange session were just verified.
                .map(index -> index.source()!=null ? index : new IndexRow(index.indexCode(),index.displayName(),
                    index.ltp(),index.previousClose(),index.changePct(),index.open(),index.high(),index.low(),
                    index.volume(),index.exchangeAt(),index.freshness(),SOURCE)).toList()))
            .map(MarketOverviewService::asStored)
            .map(snapshot -> {
                MarketSession latest = latestStartedSession(clock.instant());
                return withIndices(snapshot, snapshot.indices().stream().map(i -> classifyIndex(i, latest, clock.instant(), true)).toList());
            });
    }

    /** Only the configured, authenticated owner may receive the separate private historical fallback. */
    Overview withOwnerDailyCloses(Overview overview) {
        return withDisplaySources(withAngelDailyCloses(overview));
    }

    /** Replace a row that is not live with a newer display value; a live row is never replaced. */
    Overview withDisplaySources(Overview overview) {
        if (indexDisplaySources.isEmpty()) return overview;
        Map<String,IndexRow> rows=new LinkedHashMap<>();
        overview.indices().forEach(i->rows.put(i.indexCode(),i));
        for (var source : indexDisplaySources) {
            List<IndexRow> extra;
            try { extra = source.current(); } catch (RuntimeException unavailable) { continue; }
            for (IndexRow r : extra)
                rows.compute(r.indexCode(),(k,previous)->previous==null ? r
                    : INDEX_LIVE.equals(previous.freshness()) ? previous
                    : INDEX_LIVE.equals(r.freshness()) || r.exchangeAt().isAfter(previous.exchangeAt()) ? r : previous);
        }
        return withIndices(overview,List.copyOf(rows.values()));
    }

    Overview withAngelDailyCloses(Overview overview) {
        if(dailyCloseCache==null)return overview;
        List<IndexRow> closes;
        try { closes=dailyCloseCache.current(); } catch(RuntimeException unavailable) { return overview; }
        if(closes.isEmpty())return overview;
        Map<String,IndexRow> rows=new LinkedHashMap<>();
        overview.indices().forEach(i->rows.put(i.indexCode(),i));
        closes.forEach(i->rows.compute(i.indexCode(),(k,previous)->previous!=null && INDEX_LIVE.equals(previous.freshness())?previous:i));
        return withIndices(overview,List.copyOf(rows.values()));
    }

    /** Only reuse previously captured, calendar-verified index values.
     * An intermittent index batch failure must not erase a valid last recorded
     * index when constituent quotes keep updating the overview snapshot.
     */
    private Overview retainMissingVerifiedIndices(Overview fresh) {
        if (fresh.indices().size() >= repository.indices().size() && fresh.indices().stream().allMatch(i->!INDEX_STALE.equals(i.freshness()))) return fresh;
        Optional<Overview> stored = storedOverview();
        if (stored.isEmpty()) return fresh;
        Map<String, IndexRow> result = new LinkedHashMap<>();
        for (IndexRow row : fresh.indices()) result.put(row.indexCode(), row);
        for (IndexRow previous : stored.get().indices()) {
            if (!"ANGEL_ONE_INDEX_DAILY_CLOSE".equals(previous.source()))
                result.merge(previous.indexCode(),previous,(current,saved)->saved.exchangeAt().isAfter(current.exchangeAt())?saved:current);
        }
        return withIndices(fresh, List.copyOf(result.values()));
    }

    private boolean verifiedSessionTime(Instant timestamp) {
        if (timestamp == null || timestamp.isAfter(clock.instant())) return false;
        try {
            return calendar.isInsideCashSession(timestamp);
        } catch (DataAccessException ex) {
            return false;
        }
    }

    private static Overview withIndices(Overview source, List<IndexRow> indices) {
        return new Overview(source.generatedAt(), source.source(), source.breadthScope(),
            source.exchangeAsOf(), source.universe(), source.breadth(),
            source.gainers(), source.losers(), source.gapUp(), source.gapDown(),
            source.sectors(), indices, source.ideas());
    }

    static Overview asStored(Overview overview) {
        List<IndexRow> indices = overview.indices().stream().map(i -> new IndexRow(i.indexCode(), i.displayName(),
                i.ltp(), i.previousClose(), i.changePct(), i.open(), i.high(), i.low(), i.volume(),
                i.exchangeAt(), INDEX_STALE.equals(i.freshness()) ? INDEX_STALE : INDEX_LAST_CLOSE,i.source())).toList();
        return new Overview(overview.generatedAt(), STORED_SOURCE, overview.breadthScope(),
                overview.exchangeAsOf(), overview.universe(), overview.breadth(), overview.gainers(),
                overview.losers(), overview.gapUp(), overview.gapDown(), overview.sectors(), indices,
                List.of()); // Never replay old screening signals as current opportunities.
    }

    private void saveQuietly(Overview overview) {
        try {
            store.save(overview);
        } catch (DataAccessException | IllegalStateException ex) {
            // A failed snapshot write must not hide a verified live overview.
        }
    }

    private Overview computeLive() {
        List<MarketOverviewRepository.Member> members = repository.universe(UNIVERSE_CODE);
        List<MarketOverviewRepository.IndexDefinition> indexDefinitions = repository.indices();
        Map<String, String> tokens = repository.resolveEquityTokens(
            members.stream().map(MarketOverviewRepository.Member::tradingSymbol).toList());

        List<AngelOneQuoteDetailParser.Expected> stockExpected = new ArrayList<>();
        for (MarketOverviewRepository.Member member : members) {
            String token = tokens.get(member.tradingSymbol());
            if (token != null) stockExpected.add(new AngelOneQuoteDetailParser.Expected(token, member.tradingSymbol()));
        }
        // An index's display name is a UI label, not the provider's tradingSymbol.
        // The verified NSE index token is its canonical identity. The parser
        // expressly supports token-only identity for indices; requiring a
        // display-name match silently discarded legitimate NIFTY quote rows.


        // The provider can return positive LTP/OHLC with an exchFeedTime on a
        // non-trading holiday. Identity and price range alone do not establish
        // a real exchange trade. Validate the reported exchange timestamp against
        // the official session calendar, including special Muhurat sessions.
        // Resolve each date once to avoid one PostgreSQL holiday lookup per row.
        Map<LocalDate, MarketSession> sessions = new HashMap<>();
        // Capture the small index batches first. The broad constituent request can consume
        // the shared provider budget; a successful index result must not wait behind it.
        Map<String, AngelOneQuoteDetailParser.Detail> indexDetails = new HashMap<>();
        for (String exchange : List.of("NSE", "BSE")) {
            var expected = indexExpectations(indexDefinitions.stream().filter(d -> exchange.equals(d.exchange())).toList());
            indexDetails.putAll(validSessionQuotes(fetchInBatches(exchange, expected), clock.instant(), sessions));
        }
        Map<String, AngelOneQuoteDetailParser.Detail> stockDetails =
            validSessionQuotes(fetchInBatches(stockExpected), clock.instant(), sessions);
        // Do not mix constituents from different market sessions in the breadth calculation.
        MarketSession latestSession = latestStartedSession(clock.instant());
        stockDetails.entrySet().removeIf(e -> !currentSessionTime(e.getValue().exchangeAt(), latestSession));
        // A broker outage must not overwrite a previously verified overview
        // with an empty "success" snapshot.
        if (stockDetails.isEmpty() && indexDetails.isEmpty()) {
            throw new MarketDataException("MARKET_OVERVIEW_NO_VALID_QUOTES",
                "Market overview has no verified constituent or index quotes");
        }
        Instant observedAt = clock.instant();
        return compute(observedAt, members, tokens, stockDetails, indexDefinitions, indexDetails, indexSession(observedAt));
    }

    private IndexSession indexSession(Instant now) {
        if (!calendar.isInsideCashSession(now)) return IndexSession.CLOSED;
        LocalDate today = now.atZone(MARKET_ZONE).toLocalDate();
        return new IndexSession(true, calendar.session(today).open().toInstant());
    }

    static String indexFreshness(Instant exchangeAt, IndexSession session, Instant evaluatedAt) {
        if (!session.insideCashSession() || session.sessionOpen() == null) return INDEX_LAST_CLOSE;
        if (exchangeAt == null || exchangeAt.isAfter(evaluatedAt)) {
            return INDEX_STALE;
        }
        // A genuine older index quote is displayable as last recorded, never
        // an active LIVE index signal. STALE is reserved for invalid time evidence.
        if (exchangeAt.isBefore(session.sessionOpen())
                || Duration.between(exchangeAt, evaluatedAt).compareTo(LIVE_QUOTE_MAX_AGE) > 0) {
            return INDEX_STALE;
        }
        return INDEX_LIVE;
    }

    static List<AngelOneQuoteDetailParser.Expected> indexExpectations(
            List<MarketOverviewRepository.IndexDefinition> definitions) {
        return definitions.stream()
            .filter(d -> d.symbolToken() != null && !d.symbolToken().isBlank())
            .map(d -> new AngelOneQuoteDetailParser.Expected(d.symbolToken(), null))
            .toList();
    }

    /** Preserve provider rows only if their exchange timestamp belongs to an actual cash session. */
    private Map<String, AngelOneQuoteDetailParser.Detail> validSessionQuotes(
            Map<String, AngelOneQuoteDetailParser.Detail> providerRows, Instant evaluatedAt,
            Map<LocalDate, MarketSession> sessions) {
        Map<String, AngelOneQuoteDetailParser.Detail> trusted = new HashMap<>();
        for (Map.Entry<String, AngelOneQuoteDetailParser.Detail> entry : providerRows.entrySet()) {
            var detail = entry.getValue();
            Instant at = detail == null ? null : detail.exchangeAt();
            if (at == null || at.isAfter(evaluatedAt)) continue;
            LocalDate exchangeDate = at.atZone(MARKET_ZONE).toLocalDate();
            MarketSession session = sessions.computeIfAbsent(exchangeDate, calendar::session);
            if (!session.tradingDay() || at.isBefore(session.open().toInstant())
                    || at.isAfter(session.close().toInstant())) continue;
            trusted.put(entry.getKey(), detail);
        }
        return trusted;
    }

    private Map<String, AngelOneQuoteDetailParser.Detail> fetchInBatches(
            List<AngelOneQuoteDetailParser.Expected> expected) {
        return fetchInBatches("NSE", expected);
    }

    private Map<String, AngelOneQuoteDetailParser.Detail> fetchInBatches(String exchange,
            List<AngelOneQuoteDetailParser.Expected> expected) {
        Map<String, AngelOneQuoteDetailParser.Detail> result = new HashMap<>();
        for (int from = 0; from < expected.size(); from += PROVIDER_BATCH) {
            List<AngelOneQuoteDetailParser.Expected> chunk =
                expected.subList(from, Math.min(from + PROVIDER_BATCH, expected.size()));
            try {
                Map<String, AngelOneQuoteDetailParser.Detail> verified = "NSE".equals(exchange) ? feed.details(chunk) : feed.details(exchange, chunk);
                if (verified != null) result.putAll(verified);
            } catch (AngelOneException | MarketDataException providerFailure) {
                // Preserve independently verified rows from other successful
                // batches. Never create a quote from a failed call. An entirely
                // empty result is rejected above and the saved snapshot is used.
            }
        }
        return result;
    }

    static Overview compute(Instant generatedAt, List<MarketOverviewRepository.Member> members,
                            Map<String, String> tokenByTradingSymbol,
                            Map<String, AngelOneQuoteDetailParser.Detail> stockDetailsByToken,
                            List<MarketOverviewRepository.IndexDefinition> indexDefinitions,
                            Map<String, AngelOneQuoteDetailParser.Detail> indexDetailsByToken) {
        return compute(generatedAt, members, tokenByTradingSymbol, stockDetailsByToken, indexDefinitions,
            indexDetailsByToken, IndexSession.CLOSED);
    }

    /** Pure computation over already-verified provider rows; exposed for deterministic tests. */
    static Overview compute(Instant generatedAt, List<MarketOverviewRepository.Member> members,
                            Map<String, String> tokenByTradingSymbol,
                            Map<String, AngelOneQuoteDetailParser.Detail> stockDetailsByToken,
                            List<MarketOverviewRepository.IndexDefinition> indexDefinitions,
                            Map<String, AngelOneQuoteDetailParser.Detail> indexDetailsByToken,
                            IndexSession indexSession) {
        List<Mover> rows = new ArrayList<>();
        LocalDate sourceAsOf = null;
        int resolved = 0;
        for (MarketOverviewRepository.Member member : members) {
            if (sourceAsOf == null || member.asOf().isAfter(sourceAsOf)) sourceAsOf = member.asOf();
            String token = tokenByTradingSymbol.get(member.tradingSymbol());
            if (token == null) continue;
            resolved++;
            AngelOneQuoteDetailParser.Detail detail = stockDetailsByToken.get(token);
            if (detail == null) continue;
            rows.add(new Mover(member.tradingSymbol(), member.companyName(), member.sector(), detail.ltp(),
                detail.previousClose(), percent(detail.ltp(), detail.previousClose()),
                percent(detail.open(), detail.previousClose()), detail.exchangeAt(), detail.week52High()));
        }

        int advancers = 0;
        int decliners = 0;
        int unchanged = 0;
        Instant exchangeAsOf = null;
        for (Mover row : rows) {
            int direction = row.ltp().compareTo(row.previousClose());
            if (direction > 0) advancers++;
            else if (direction < 0) decliners++;
            else unchanged++;
            exchangeAsOf = latest(exchangeAsOf, row.exchangeAt());
        }

        List<Mover> gainers = rows.stream().filter(r -> r.ltp().compareTo(r.previousClose()) > 0)
            .sorted(Comparator.comparing(Mover::changePct).reversed().thenComparing(Mover::tradingSymbol))
            .limit(LIST_LIMIT).toList();
        List<Mover> losers = rows.stream().filter(r -> r.ltp().compareTo(r.previousClose()) < 0)
            .sorted(Comparator.comparing(Mover::changePct).thenComparing(Mover::tradingSymbol))
            .limit(LIST_LIMIT).toList();
        List<Mover> gapUp = rows.stream().filter(r -> r.gapPct().signum() > 0)
            .sorted(Comparator.comparing(Mover::gapPct).reversed().thenComparing(Mover::tradingSymbol))
            .limit(LIST_LIMIT).toList();
        List<Mover> gapDown = rows.stream().filter(r -> r.gapPct().signum() < 0)
            .sorted(Comparator.comparing(Mover::gapPct).thenComparing(Mover::tradingSymbol))
            .limit(LIST_LIMIT).toList();

        Map<String, List<Mover>> bySector = new TreeMap<>();
        for (Mover row : rows) bySector.computeIfAbsent(row.sector(), k -> new ArrayList<>()).add(row);
        List<SectorSummary> sectors = new ArrayList<>();
        for (Map.Entry<String, List<Mover>> entry : bySector.entrySet()) {
            List<Mover> group = entry.getValue();
            BigDecimal sum = BigDecimal.ZERO;
            int up = 0;
            int down = 0;
            for (Mover row : group) {
                sum = sum.add(row.changePct());
                int direction = row.ltp().compareTo(row.previousClose());
                if (direction > 0) up++;
                else if (direction < 0) down++;
            }
            BigDecimal average = sum.divide(BigDecimal.valueOf(group.size()), 2, RoundingMode.HALF_UP);
            sectors.add(new SectorSummary(entry.getKey(), group.size(), up, down, average));
        }
        sectors.sort(Comparator.comparing(SectorSummary::avgChangePct).reversed()
            .thenComparing(SectorSummary::sector));

        List<IndexRow> indices = new ArrayList<>();
        Map<String, IndexRow> indexByCode = new LinkedHashMap<>();
        for (MarketOverviewRepository.IndexDefinition definition : indexDefinitions) {
            AngelOneQuoteDetailParser.Detail detail = indexDetailsByToken.get(definition.symbolToken());
            if (detail == null) continue;
            indexByCode.put(definition.indexCode(), new IndexRow(definition.indexCode(), definition.displayName(),
                detail.ltp(), detail.previousClose(), percent(detail.ltp(), detail.previousClose()),
                detail.open(), detail.high(), detail.low(), detail.volume(), detail.exchangeAt(),
                indexFreshness(detail.exchangeAt(), indexSession, generatedAt)));
        }
        indices.addAll(indexByCode.values());

        return new Overview(generatedAt, SOURCE, BREADTH_SCOPE, exchangeAsOf,
            new Universe(UNIVERSE_CODE, sourceAsOf, members.size(), resolved, rows.size()),
            new Breadth(advancers, decliners, unchanged, rows.size()),
            gainers, losers, gapUp, gapDown, sectors, indices,
            ideas(rows, generatedAt, indexSession));
    }

    static List<Idea> ideas(List<Mover> rows, Instant generatedAt, IndexSession session) {
        // Market ideas are ephemeral screening observations, not historical investment advice.
        // Do not publish them outside an exchange session or from expired/future ticks.
        if (!session.insideCashSession() || session.sessionOpen() == null) return List.of();
        List<Idea> hits = new ArrayList<>();
        for (Mover row : rows) {
            Instant tick = row.exchangeAt();
            if (tick == null || tick.isBefore(session.sessionOpen()) || tick.isAfter(generatedAt)
                    || Duration.between(tick, generatedAt).compareTo(LIVE_QUOTE_MAX_AGE) > 0) {
                continue;
            }
            String signal = null;
            if (row.week52High() != null && row.ltp().compareTo(row.week52High()) >= 0) signal = "BREAKOUT";
            else if (row.changePct().compareTo(MOMENTUM_PCT) >= 0) signal = "MOMENTUM";
            else if (row.gapPct().compareTo(GAP_UP_PCT) >= 0) signal = "GAP_UP";
            if (signal == null) continue;
            hits.add(new Idea(row.tradingSymbol(), row.companyName(), row.ltp(), row.changePct(),
                row.gapPct(), signal, row.exchangeAt()));
        }
        hits.sort(Comparator.comparing(Idea::changePct).reversed().thenComparing(Idea::tradingSymbol));
        return hits.size() > LIST_LIMIT ? new ArrayList<>(hits.subList(0, LIST_LIMIT)) : hits;
    }

    private static BigDecimal percent(BigDecimal value, BigDecimal base) {
        return value.subtract(base).multiply(BigDecimal.valueOf(100))
            .divide(base, 2, RoundingMode.HALF_UP);
    }

    private static Instant latest(Instant current, Instant candidate) {
        if (candidate == null) return current;
        return current == null || candidate.isAfter(current) ? candidate : current;
    }
}
