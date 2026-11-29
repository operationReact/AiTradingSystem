package in.aitradingsystem.news.feature;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import in.aitradingsystem.news.analysis.NewsAnalysisParser.FinancialMetric;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Read-only as-of lookup of analyzed news for one instrument. Reuses the existing analyzer tables
 * (news_articles, news_analyses); it does not ingest, scrape or call an AI provider.
 *
 * <p>Timestamp rule: only the latest analysis created at or before {@code asOf} is considered for
 * each article, and the article must have been published AND locally ingested by {@code asOf}.
 * Sources are independently required to have current and at-decision stored rights for
 * INGEST, RETAIN, DISPLAY and NLP_TRANSFER. A publisher timestamp cannot backdate when
 * MintTick actually observed an article. This still does not verify model-reported issuer impact.
 */
@Service
public class NewsFeatureService {
    static final int MAX_ROWS = 200;
    static final int MAX_EVIDENCE = 20;
    private static final Pattern SAFE_BASE_SYMBOL = Pattern.compile("[A-Z0-9&]{1,20}");
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final TypeReference<List<FinancialMetric>> FINANCIAL_METRICS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final ObjectProvider<FnoUnderlyingCatalogueAdapter> fnoAdapter;

    public NewsFeatureService(JdbcClient jdbc, ObjectMapper mapper,
            @Value("${app.news.mind-context.enabled:false}") boolean enabled,
            ObjectProvider<FnoUnderlyingCatalogueAdapter> fnoAdapter) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.enabled = enabled;
        this.fnoAdapter = fnoAdapter;
    }

    /** Rollout flag. When false, scans do not attach news context at all. */
    public boolean enabled() {
        return enabled;
    }

    /** Stable JSON for persistence on a candidate. */
    public String toJson(NewsContext context) {
        try {
            return mapper.writeValueAsString(context);
        } catch (Exception e) {
            throw new IllegalStateException("News context could not be serialized", e);
        }
    }

    /**
     * As-of news context for one instrument, with the F&amp;O underlying resolution attached when the
     * catalogue adapter is available. The resolution never changes a news fact. Without the adapter
     * the F&amp;O fields stay null, which reads as "not resolved", never as "not listed".
     */
    public NewsContext contextFor(long instrumentId, String tradingSymbol, Instant asOf) {
        NewsContext context = contextFromNews(instrumentId, tradingSymbol, asOf);
        FnoUnderlyingCatalogueAdapter adapter = fnoAdapter.getIfAvailable();
        if (adapter == null) return context;
        return context.withFno(adapter.resolveAsOf(baseSymbol(tradingSymbol), asOf));
    }

    private NewsContext contextFromNews(long instrumentId, String tradingSymbol, Instant asOf) {
        String base = baseSymbol(tradingSymbol);
        if (!SAFE_BASE_SYMBOL.matcher(base).matches()) {
            return new NewsContext(NewsFeaturePolicy.CONTRACT, instrumentId, tradingSymbol, asOf,
                NewsContext.STATUS_NO_COVERAGE, null, "UNKNOWN", "UNKNOWN", 0, 0, List.of(), NewsContext.LIMITATIONS,
                false, null, null);
        }
        List<Row> rows = jdbc.sql("""
                SELECT x.article_id, x.source, x.title, x.url, x.published_at,
                       x.analysis_status, x.provider, x.model, x.sentiment, x.direction_score,
                       x.confidence, x.materiality, x.horizon, x.contradiction, x.ambiguity,
                       x.impacted_symbols, x.evidence, x.analysis_created_at, x.category,
                       x.event_type, x.financial_metrics
                  FROM (
                      SELECT DISTINCT ON (a.id)
                             a.id AS article_id, a.source,
                             COALESCE(an.headline_english, a.title) AS title, a.url, a.published_at,
                             an.status AS analysis_status, an.provider, an.model, an.sentiment,
                             an.direction_score, an.confidence, an.materiality, an.horizon,
                             an.contradiction, an.ambiguity, an.impacted_symbols, an.evidence,
                             an.created_at AS analysis_created_at, an.category,
                             an.event_type, an.financial_metrics
                        FROM news_articles a
                        JOIN news_analyses an ON an.article_id = a.id
                        JOIN news_source_policy rights ON rights.source_id = a.source
                       WHERE rights.license_state = 'APPROVED'
                         AND 'INGEST' = ANY(rights.permitted_uses)
                         AND 'RETAIN' = ANY(rights.permitted_uses)
                         AND 'DISPLAY' = ANY(rights.permitted_uses)
                         AND 'NLP_TRANSFER' = ANY(rights.permitted_uses)
                         AND rights.effective_from <= :asOf
                         AND rights.updated_at <= :asOf
                         AND rights.effective_from <= CURRENT_TIMESTAMP
                         AND (rights.effective_to IS NULL OR :asOf < rights.effective_to)
                         AND (rights.effective_to IS NULL OR CURRENT_TIMESTAMP < rights.effective_to)
                         AND a.ingested_at <= :asOf
                         AND a.published_at <= :asOf
                         AND a.published_at > :lookbackStart
                         AND an.created_at <= :asOf
                         AND a.id IN (
                             SELECT m.article_id FROM news_analyses m
                              WHERE m.created_at <= :asOf
                                AND (m.impacted_symbols LIKE :plain OR m.impacted_symbols LIKE :eq)
                         )
                       ORDER BY a.id, an.created_at DESC, an.id DESC
                  ) x
                 ORDER BY x.published_at DESC, x.article_id
                 LIMIT :limit
                """)
            .param("asOf", offset(asOf))
            .param("lookbackStart", offset(asOf.minus(NewsFeaturePolicy.LOOKBACK)))
            .param("plain", "%\"" + base + "\"%")
            .param("eq", "%\"" + base + "-EQ\"%")
            .param("limit", MAX_ROWS)
            .query((rs, n) -> new Row(
                rs.getObject("article_id", java.util.UUID.class).toString(),
                rs.getString("source"),
                rs.getString("title"),
                rs.getString("url"),
                rs.getObject("published_at", OffsetDateTime.class).toInstant(),
                rs.getString("analysis_status"),
                rs.getString("provider"),
                rs.getString("model"),
                rs.getString("sentiment"),
                rs.getBigDecimal("direction_score"),
                rs.getBigDecimal("confidence"),
                rs.getBigDecimal("materiality"),
                rs.getString("horizon"),
                (Boolean) rs.getObject("contradiction"),
                (Boolean) rs.getObject("ambiguity"),
                rs.getString("impacted_symbols"),
                rs.getString("evidence"),
                rs.getObject("analysis_created_at", OffsetDateTime.class).toInstant(),
                rs.getString("category"), rs.getString("event_type"), metrics(rs.getString("financial_metrics"))))
            .list();

        List<NewsFeaturePolicy.Evaluated> evaluated = new ArrayList<>();
        List<NewsContext.Evidence> evidence = new ArrayList<>();
        boolean blackoutActive = false;
        for (Row row : rows) {
            boolean verified = symbols(row.impactedSymbols()).stream()
                .anyMatch(s -> baseSymbol(s).equals(base));
            // Unknown contradiction/ambiguity is treated as uncertain: it must never add direction.
            NewsFeaturePolicy.Candidate candidate = new NewsFeaturePolicy.Candidate(
                row.publishedAt(), row.analysisCreatedAt(), row.analysisStatus(), row.horizon(),
                row.directionScore(), row.confidence(), row.materiality(),
                !Boolean.FALSE.equals(row.contradiction()), !Boolean.FALSE.equals(row.ambiguity()),
                verified);
            NewsFeaturePolicy.Status status = NewsFeaturePolicy.classify(candidate, asOf);
            evaluated.add(new NewsFeaturePolicy.Evaluated(candidate, status));
            NewsEventClassifier.EventClass eventClass = NewsEventClassifier.classify(row.category());
            java.time.Instant validUntil = NewsFeaturePolicy.validUntil(row.publishedAt(), row.horizon());
            java.time.Instant blackoutUntil = NewsEventClassifier.blackoutUntil(eventClass, row.materiality(), row.publishedAt());
            boolean included = status == NewsFeaturePolicy.Status.INCLUDED;
            if (included && NewsEventClassifier.inBlackout(blackoutUntil, asOf)) blackoutActive = true;
            if (evidence.size() < MAX_EVIDENCE) {
                evidence.add(new NewsContext.Evidence(
                    row.articleId(), row.source(), englishProjection(row.title()), row.url(), row.publishedAt(),
                    row.analysisCreatedAt(), validUntil,
                    row.horizon(), row.sentiment(), row.directionScore(), row.confidence(), row.materiality(),
                    row.provider(), row.model(), truncate(row.evidence(), 300), status.name(),
                    included, eventClass.name(), row.eventType(), row.financialMetrics(),
                    NewsFreshness.of(row.publishedAt(), validUntil, asOf).name(), blackoutUntil));
            }
        }

        NewsFeaturePolicy.Aggregate aggregate = NewsFeaturePolicy.aggregate(evaluated);
        String status = rows.isEmpty() ? NewsContext.STATUS_NO_COVERAGE
            : aggregate.includedCount() > 0 ? NewsContext.STATUS_INCLUDED_EVIDENCE
            : NewsContext.STATUS_NO_INCLUDED_EVIDENCE;
        return new NewsContext(NewsFeaturePolicy.CONTRACT, instrumentId, tradingSymbol, asOf, status,
            aggregate.netDirection(), aggregate.direction(), aggregate.uncertainty(),
            aggregate.includedCount(), aggregate.excludedCount(), List.copyOf(evidence),
            NewsContext.LIMITATIONS, blackoutActive, null, null);
    }

    /** Upper-case base symbol: NSE equity series suffix "-EQ" is dropped for comparison. */
    static String baseSymbol(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toUpperCase(Locale.ROOT);
        return s.endsWith("-EQ") ? s.substring(0, s.length() - 3) : s;
    }

    private List<String> symbols(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, STRING_LIST);
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<FinancialMetric> metrics(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<FinancialMetric> parsed = mapper.readValue(json, FINANCIAL_METRICS);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String englishProjection(String value) {
        if (value == null || value.isBlank()) return "";
        boolean nonLatinLetters = value.codePoints().anyMatch(cp -> Character.isLetter(cp)
            && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN);
        return nonLatinLetters ? "English translation pending" : value;
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static OffsetDateTime offset(Instant value) {
        return OffsetDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private record Row(String articleId, String source, String title, String url, Instant publishedAt,
                       String analysisStatus, String provider, String model, String sentiment,
                       BigDecimal directionScore, BigDecimal confidence, BigDecimal materiality,
                       String horizon, Boolean contradiction, Boolean ambiguity, String impactedSymbols,
                       String evidence, Instant analysisCreatedAt, String category, String eventType,
                       List<FinancialMetric> financialMetrics) {}
}
