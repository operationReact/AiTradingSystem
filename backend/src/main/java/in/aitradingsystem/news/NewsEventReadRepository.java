package in.aitradingsystem.news;

import in.aitradingsystem.common.PageResponse;
import java.time.Instant;
import java.time.Duration;
import java.sql.Timestamp;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Rights-filtered, read-only projection of the immutable news event ledger.
 * The current event version is shown only when its known-at time is not future.
 * At least one evidence source must have current DISPLAY permission; an internal
 * ledger receipt is not itself a license to redistribute publisher information.
 */
@Repository
public class NewsEventReadRepository {
    private static final String FROM = """
            FROM news_canonical_event e
            JOIN news_event_version v
              ON v.event_id = e.event_id AND v.version = e.current_version
            JOIN LATERAL (
                SELECT r.source_id, r.source_url, r.title, r.published_at,
                       r.first_observed_at, p.publisher
                  FROM news_event_evidence proof
                  JOIN news_ingest_receipt r ON r.receipt_id = proof.receipt_id
                  JOIN news_source_policy p ON p.source_id = r.source_id
                 WHERE proof.event_id = e.event_id AND proof.version = v.version
                   AND p.license_state = 'APPROVED'
                   AND 'DISPLAY' = ANY(p.permitted_uses)
                   AND p.effective_from <= CURRENT_TIMESTAMP
                   AND (p.effective_to IS NULL OR CURRENT_TIMESTAMP < p.effective_to)
                   AND proof.observed_at <= CURRENT_TIMESTAMP
                   AND r.first_observed_at <= CURRENT_TIMESTAMP
                 ORDER BY proof.observed_at ASC, r.receipt_id ASC
                 LIMIT 1
            ) src ON TRUE
            LEFT JOIN LATERAL (
                SELECT an.headline_english
                  FROM news_articles a
                  JOIN news_analyses an ON an.article_id = a.id
                 WHERE a.source = src.source_id AND a.url = src.source_url
                   AND an.status = 'ANALYZED'
                   AND an.headline_english IS NOT NULL AND btrim(an.headline_english) <> ''
                 ORDER BY an.created_at DESC, an.id DESC
                 LIMIT 1
            ) translation ON TRUE
           WHERE e.first_seen_at <= CURRENT_TIMESTAMP
             AND v.effective_known_at <= CURRENT_TIMESTAMP
            """;

    private final JdbcTemplate jdbc;

    public NewsEventReadRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<EventCard> events(int page, int size, String sourceId) {
        return events(page, size, sourceId, null, null, 0);
    }

    /**
     * All filters apply after current publisher DISPLAY rights and known-at checks.
     * A blank query does not enable fuzzy issuer mapping or stock inference.
     */
    public PageResponse<EventCard> events(
        int page, int size, String sourceId, String category, String headlineQuery, int windowDays) {
        if (page < 0 || page > 200 || size < 1 || size > 50
            || (sourceId != null && sourceId.length() > 80)
            || (category != null && category.length() > 40)
            || (headlineQuery != null && headlineQuery.length() > 100)
            || (windowDays != 0 && windowDays != 1 && windowDays != 7 && windowDays != 30)) {
            throw new IllegalArgumentException("Invalid bounded news event query");
        }
        StringBuilder filters = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (sourceId != null && !sourceId.isBlank()) {
            filters.append(" AND src.source_id = ? ");
            args.add(sourceId.trim());
        }
        if (category != null && !category.isBlank()) {
            filters.append(" AND v.category = ? ");
            args.add(category.trim().toUpperCase(Locale.ROOT));
        }
        if (headlineQuery != null && !headlineQuery.isBlank()) {
            // Escape SQL LIKE metacharacters: "%" and "_" in a user query are
            // literal headline text, not unbounded wildcards or SQL fragments.
            String query = headlineQuery.strip().toLowerCase(Locale.ROOT)
                .replace("#", "##").replace("%", "#%").replace("_", "#_");
            filters.append(" AND LOWER(COALESCE(translation.headline_english, src.title)) LIKE ? ESCAPE '#' ");
            args.add("%" + query + "%");
        }
        if (windowDays > 0) {
            filters.append(" AND e.first_seen_at >= ? ");
            args.add(Timestamp.from(Instant.now().minus(Duration.ofDays(windowDays))));
        }
        String filterSql = filters.toString();
        Long count = jdbc.queryForObject("SELECT count(*) " + FROM + filterSql,
            Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<EventCard> items = jdbc.query("""
                SELECT e.event_id, e.current_version, e.event_class, e.status,
                       v.category, v.effective_known_at, v.retraction,
                       COALESCE(translation.headline_english, src.title) AS title,
                       src.source_id, src.publisher, src.source_url,
                       src.published_at, src.first_observed_at
                """ + FROM + filterSql + """
                ORDER BY e.first_seen_at DESC, e.event_id DESC
                LIMIT ? OFFSET ?
                """, (rs, index) -> new EventCard(
                    rs.getObject("event_id", UUID.class),
                    rs.getInt("current_version"),
                    englishProjection(rs.getString("title")), rs.getString("event_class"),
                    rs.getString("category"),
                    rs.getBoolean("retraction") ? "RETRACTED" : rs.getString("status"),
                    rs.getString("source_id"), rs.getString("publisher"),
                    rs.getString("source_url"),
                    rs.getTimestamp("published_at") == null ? null
                        : rs.getTimestamp("published_at").toInstant(),
                    rs.getTimestamp("first_observed_at").toInstant(),
                    rs.getTimestamp("effective_known_at").toInstant(),
                    "UNVERIFIED"),
                pageArgs.toArray());
        return PageResponse.of(List.copyOf(items), page, size, count == null ? 0 : count);
    }

    private static String englishProjection(String value) {
        if (value == null || value.isBlank()) return "";
        boolean nonLatinLetters = value.codePoints().anyMatch(cp -> Character.isLetter(cp)
            && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN);
        return nonLatinLetters ? "English translation pending" : value;
    }

    /**
     * An event card does not imply issuer linkage or sentiment. The original
     * publisher headline is shown; no model-generated number or stock signal.
     */
    public record EventCard(
        UUID eventId, int version, String headline, String eventClass,
        String category, String eventStatus, String sourceId, String publisher,
        String sourceUrl, Instant publishedAt, Instant firstObservedAt,
        Instant effectiveKnownAt, String instrumentResolutionStatus) {}
}
