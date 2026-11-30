package in.aitradingsystem.news;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.common.PageResponse;
import in.aitradingsystem.config.NewsProperties;
import in.aitradingsystem.news.analysis.NewsAnalysisParser.FinancialMetric;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Agent 1 (News Ingestion): normalizes, deduplicates and stores articles. Ingestion never calls an AI model. */
@Service
public class NewsService {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final NewsProperties props;

    public NewsService(JdbcClient jdbc, ObjectMapper mapper, NewsProperties props) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.props = props;
    }

    public record ArticleInput(
        @NotBlank @Size(max = 80) String source,
        @Size(max = 200) String externalId,
        @NotBlank @Size(max = 500) String title,
        @NotBlank @Size(max = 2000) String url,
        @Size(max = 2000) String excerpt,
        @NotNull Instant publishedAt) {}

    public record IngestRequest(@NotNull @Valid @Size(min = 1, max = 50) List<ArticleInput> articles) {}

    public record IngestResult(int received, int inserted, int duplicates) {}

    public record AnalysisView(
        UUID id,
        String status,
        String headlineEnglish,
        String summaryEnglish,
        String provider,
        String model,
        String sentiment,
        BigDecimal directionScore,
        String category,
        BigDecimal confidence,
        BigDecimal materiality,
        String horizon,
        BigDecimal novelty,
        Boolean contradiction,
        Boolean ambiguity,
        String eventType,
        List<FinancialMetric> financialMetrics,
        List<String> impactedSymbols,
        String evidence,
        List<String> risks,
        String providerRequestId,
        Instant sourceAvailableAt,
        String promptHash,
        String requestFingerprint,
        String responseFingerprint,
        String errorCode,
        int latencyMs,
        Instant analyzedAt) {}

    public record ArticleView(UUID id, String source, String title, String url, String excerpt, Instant publishedAt,
        Instant ingestedAt, AnalysisView analysis) {}

    public record NewsStatusView(String provider, boolean configured, String model, long articleCount,
        Instant lastIngestedAt, Instant lastSuccessfulAnalysisAt, String lastErrorCode, Instant lastErrorAt) {}

    @org.springframework.transaction.annotation.Transactional
    public IngestResult ingest(IngestRequest request) {
        int inserted = 0;
        for (ArticleInput a : request.articles()) {
            String url = normalizeUrl(a.url());
            int rows = jdbc.sql("""
                    INSERT INTO news_articles (id, url_hash, source, external_id, title, url, excerpt, published_at)
                    VALUES (:id, :hash, :source, :externalId, :title, :url, :excerpt, :publishedAt)
                    ON CONFLICT (url_hash) DO NOTHING
                    """)
                .param("id", UUID.randomUUID())
                .param("hash", sha256(url))
                .param("source", a.source().trim())
                .param("externalId", blankToNull(a.externalId()))
                .param("title", a.title().trim())
                .param("url", url)
                .param("excerpt", blankToNull(a.excerpt()))
                .param("publishedAt", java.time.OffsetDateTime.ofInstant(a.publishedAt(), java.time.ZoneOffset.UTC))
                .update();
            inserted += rows;
        }
        return new IngestResult(request.articles().size(), inserted, request.articles().size() - inserted);
    }

    public PageResponse<ArticleView> articles(int page, int size) {
        return articles(page, size, null);
    }

    /** Returns only the latest successfully analyzed items whose exact impacted-symbol list matches. */
    public PageResponse<ArticleView> articles(int page, int size, String symbol) {
        // The customer-facing list must not expose content from unknown, unapproved,
        // expired or revoked sources merely because articles remain in the audit DB.
        // A stock-filtered result requires a current successful analysis for that exact symbol.
        String symbolFilter = symbol == null ? "" : """
            AND EXISTS (
                SELECT 1 FROM (
                    SELECT x.status, x.impacted_symbols FROM news_analyses x
                     WHERE x.article_id = a.id ORDER BY x.created_at DESC, x.id DESC LIMIT 1
                ) latest
                 WHERE latest.status = 'ANALYZED'
                   AND CAST(latest.impacted_symbols AS jsonb) @> CAST(:symbolJson AS jsonb)
            )
            """;
        var countQuery = jdbc.sql("SELECT count(*) FROM news_articles a " + DISPLAY_ALLOWED + symbolFilter);
        var itemQuery = jdbc.sql(ARTICLE_SELECT + DISPLAY_ALLOWED + symbolFilter + """
                ORDER BY a.published_at DESC
                LIMIT :limit OFFSET :offset
                """);
        if (symbol != null) {
            String symbolJson = mapper.createArrayNode().add(symbol).toString();
            countQuery.param("symbolJson", symbolJson);
            itemQuery.param("symbolJson", symbolJson);
        }
        long total = countQuery.query(Long.class).single();
        List<ArticleView> items = itemQuery
            .param("limit", size)
            .param("offset", (long) page * size)
            .query(this::mapArticle)
            .list();
        return PageResponse.of(items, page, size, total);
    }

    public java.util.Optional<ArticleView> findArticle(UUID id) {
        return jdbc.sql(ARTICLE_SELECT + "WHERE a.id = :id")
            .param("id", id)
            .query(this::mapArticle)
            .optional();
    }

    /**
     * Customer-facing single-article lookup. Applies the same default-deny DISPLAY rights clause as
     * the customer list, so unapproved, expired or revoked publisher content is not returned.
     */
    public java.util.Optional<ArticleView> findDisplayableArticle(UUID id) {
        return jdbc.sql(ARTICLE_SELECT + DISPLAY_ALLOWED + " AND a.id = :id")
            .param("id", id)
            .query(this::mapArticle)
            .optional();
    }

    private static final String DISPLAY_ALLOWED = """
        WHERE EXISTS (
            SELECT 1 FROM news_source_policy p
             WHERE p.source_id = a.source
               AND p.license_state = 'APPROVED'
               AND 'DISPLAY' = ANY(p.permitted_uses)
               AND p.effective_from <= CURRENT_TIMESTAMP
               AND (p.effective_to IS NULL OR CURRENT_TIMESTAMP < p.effective_to)
        )
        """;

    private static final String ARTICLE_SELECT = """
        SELECT a.id, a.source, a.title, a.url, a.excerpt, a.published_at, a.ingested_at,
               an.id AS an_id, an.status, an.headline_english, an.summary_english,
               an.provider, an.model, an.sentiment, an.direction_score,
               an.category, an.confidence, an.materiality, an.horizon, an.novelty,
               an.contradiction, an.ambiguity, an.impacted_symbols, an.evidence, an.risks,
               an.event_type, an.financial_metrics,
               an.provider_request_id, an.source_available_at, an.prompt_hash,
               an.request_fingerprint, an.response_fingerprint,
               an.error_code, an.latency_ms, an.created_at AS analyzed_at
        FROM news_articles a
        LEFT JOIN LATERAL (
            SELECT x.* FROM news_analyses x WHERE x.article_id = a.id ORDER BY x.created_at DESC LIMIT 1
        ) an ON true
        """;

    private ArticleView mapArticle(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        AnalysisView analysis = null;
        if (rs.getObject("an_id") != null) {
            analysis = new AnalysisView(
                rs.getObject("an_id", UUID.class),
                rs.getString("status"),
                rs.getString("headline_english"),
                rs.getString("summary_english"),
                rs.getString("provider"),
                rs.getString("model"),
                rs.getString("sentiment"),
                rs.getBigDecimal("direction_score"),
                rs.getString("category"),
                rs.getBigDecimal("confidence"),
                rs.getBigDecimal("materiality"),
                rs.getString("horizon"),
                rs.getBigDecimal("novelty"),
                (Boolean) rs.getObject("contradiction"),
                (Boolean) rs.getObject("ambiguity"),
                rs.getString("event_type"),
                readFinancialMetrics(rs.getString("financial_metrics")),
                readList(rs.getString("impacted_symbols")),
                rs.getString("evidence"),
                readList(rs.getString("risks")),
                rs.getString("provider_request_id"),
                instant(rs.getObject("source_available_at", java.time.OffsetDateTime.class)),
                rs.getString("prompt_hash"),
                rs.getString("request_fingerprint"),
                rs.getString("response_fingerprint"),
                rs.getString("error_code"),
                rs.getInt("latency_ms"),
                rs.getTimestamp("analyzed_at").toInstant());
        }
        return new ArticleView(
            rs.getObject("id", UUID.class),
            rs.getString("source"),
            rs.getString("title"),
            rs.getString("url"),
            rs.getString("excerpt"),
            rs.getTimestamp("published_at").toInstant(),
            rs.getTimestamp("ingested_at").toInstant(),
            analysis);
    }

    public NewsStatusView status() {
        String provider = props.provider();
        boolean configured = switch (provider) {
            case "GEMINI" -> notBlank(props.geminiApiKey());
            case "CLAUDE" -> notBlank(props.claudeApiKey());
            default -> false;
        };
        String model = switch (provider) {
            case "GEMINI" -> props.geminiModel();
            case "CLAUDE" -> props.claudeModel();
            default -> null;
        };
        long count = jdbc.sql("SELECT count(*) FROM news_articles").query(Long.class).single();
        Instant lastIngested = instant(jdbc.sql("SELECT max(ingested_at) FROM news_articles")
            .query(java.time.OffsetDateTime.class).optional().orElse(null));
        Instant lastSuccess = instant(jdbc.sql("SELECT max(created_at) FROM news_analyses WHERE status = 'ANALYZED'")
            .query(java.time.OffsetDateTime.class).optional().orElse(null));
        LastError lastError = jdbc.sql("""
                SELECT error_code, created_at FROM news_analyses WHERE status = 'FAILED'
                ORDER BY created_at DESC LIMIT 1
                """)
            .query((rs, n) -> new LastError(rs.getString("error_code"), rs.getTimestamp("created_at").toInstant()))
            .optional().orElse(null);
        return new NewsStatusView(
            provider,
            configured,
            model,
            count,
            lastIngested,
            lastSuccess,
            lastError == null ? null : lastError.code(),
            lastError == null ? null : lastError.at());
    }

    private record LastError(String code, Instant at) {}

    private static Instant instant(java.time.OffsetDateTime ts) {
        return ts == null ? null : ts.toInstant();
    }

    /** Stable key for deduplication: lower-cased scheme and host, no fragment, no trailing slash. */
    static String normalizeUrl(String raw) {
        try {
            URI u = new URI(raw.trim());
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) {
                throw new IllegalArgumentException("url must be http or https");
            }
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getRawPath() == null ? "" : u.getRawPath().replaceAll("/+$", "");
            String query = u.getRawQuery() == null ? "" : "?" + u.getRawQuery();
            return scheme + "://" + host + path + query;
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("url is not a valid URI");
        }
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private List<String> readList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<FinancialMetric> readFinancialMetrics(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, new TypeReference<List<FinancialMetric>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
