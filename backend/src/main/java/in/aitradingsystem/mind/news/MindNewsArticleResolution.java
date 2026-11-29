package in.aitradingsystem.mind.news;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * News-first bridge: one displayable analyzed article, its timing, and how each analyzer-named symbol
 * resolves to a canonical active NSE cash-equity instrument. It carries no decision. The Mind decision
 * for a RESOLVED instrument comes from {@code /api/customer/mind/v1/news-decision} at {@link #asOf()}.
 */
public record MindNewsArticleResolution(
    String contract,
    UUID articleId,
    String source,
    String title,
    String url,
    Instant publishedAt,
    Instant ingestedAt,
    Instant analyzedAt,
    String analysisStatus,
    String horizon,
    String sentiment,
    String category,
    /** Resolution instant. Use it as the decision cutoff so the article's timing is evaluated consistently. */
    Instant asOf,
    /** End of the validity window implied by the analysis horizon, measured from publication. */
    Instant validUntil,
    /** True when the article is published at or before asOf and still inside its validity window then. */
    boolean withinValidityAtAsOf,
    List<String> impactedSymbols,
    List<SymbolResolution> symbols,
    List<String> limitations) {

    /**
     * @param status     RESOLVED, AMBIGUOUS, NOT_FOUND or INVALID_SYMBOL
     * @param instrumentId canonical instrument id, only when RESOLVED
     * @param matchCount  number of active NSE cash-equity matches inspected (capped)
     */
    public record SymbolResolution(
        String symbol,
        String status,
        Long instrumentId,
        String tradingSymbol,
        String exchange,
        int matchCount) {}

    public static final List<String> LIMITATIONS = List.of(
        "Symbols are the analyzer's model output. A RESOLVED result means exactly one active NSE cash-equity instrument has that base symbol at this resolution instant.",
        "Resolution uses the current active catalogue, not a historical listing. Point-in-time issuer proof is a separate verified-news evidence endpoint.",
        "AMBIGUOUS and NOT_FOUND symbols never receive a Mind decision. Indices and non-cash names are not resolved here.",
        "Research context only. Resolving a symbol does not create, size, submit or authorize an order.");
}
