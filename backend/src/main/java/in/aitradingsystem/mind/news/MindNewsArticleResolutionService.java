package in.aitradingsystem.mind.news;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.news.NewsService;
import in.aitradingsystem.news.NewsService.AnalysisView;
import in.aitradingsystem.news.NewsService.ArticleView;
import in.aitradingsystem.news.feature.NewsFeaturePolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Resolves one displayable, analyzed news article to the canonical instruments its analysis names.
 *
 * <p>The analyzer's {@code impactedSymbols} are model output: uppercase, free text, and not necessarily
 * an exchange ticker. This service never guesses. Each base symbol maps to an active NSE cash-equity
 * instrument only when the active catalogue holds exactly one {@code BASE-EQ} row. Zero matches report
 * NOT_FOUND (indices and non-cash names land here); several matches report AMBIGUOUS. Neither produces
 * a decision.
 *
 * <p>Timing is preserved for the caller: publication, ingestion and analysis instants, the validity
 * window implied by the analysis horizon, and whether the article is still inside it at the resolution
 * instant. Only DISPLAY-permitted articles are resolved.
 */
@Service
public class MindNewsArticleResolutionService {
    public static final String CONTRACT = "mind.news-article-resolution.v1";
    static final int MAX_MATCHES_CHECKED = 3;
    private static final Pattern BASE_SYMBOL = Pattern.compile("[A-Z0-9&]{1,20}");

    public static final String RESOLVED = "RESOLVED";
    public static final String AMBIGUOUS = "AMBIGUOUS";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String INVALID_SYMBOL = "INVALID_SYMBOL";

    private final NewsService news;
    private final InstrumentMasterService instruments;
    private final Clock clock;

    public MindNewsArticleResolutionService(NewsService news, InstrumentMasterService instruments, Clock clock) {
        this.news = news;
        this.instruments = instruments;
        this.clock = clock;
    }

    /** Empty when the article is absent or not permitted for customer display. */
    public Optional<MindNewsArticleResolution> resolve(UUID articleId) {
        if (articleId == null) return Optional.empty();
        return news.findDisplayableArticle(articleId).map(this::resolveArticle);
    }

    private MindNewsArticleResolution resolveArticle(ArticleView article) {
        Instant asOf = clock.instant();
        AnalysisView analysis = article.analysis();
        boolean analyzed = analysis != null && "ANALYZED".equals(analysis.status());
        List<String> impacted = analyzed && analysis.impactedSymbols() != null
            ? List.copyOf(analysis.impactedSymbols()) : List.of();
        String horizon = analyzed ? analysis.horizon() : null;
        Instant validUntil = NewsFeaturePolicy.validUntil(article.publishedAt(), horizon);
        boolean withinValidity = !article.publishedAt().isAfter(asOf) && asOf.isBefore(validUntil);

        List<MindNewsArticleResolution.SymbolResolution> symbols = new ArrayList<>();
        if (analyzed) {
            for (String base : baseSymbols(impacted)) {
                symbols.add(resolveSymbol(base));
            }
        }

        return new MindNewsArticleResolution(
            CONTRACT, article.id(), article.source(), article.title(), article.url(),
            article.publishedAt(), article.ingestedAt(),
            analyzed ? analysis.analyzedAt() : null,
            analysis == null ? "NOT_ANALYZED" : analysis.status(),
            horizon,
            analyzed ? analysis.sentiment() : null,
            analyzed ? analysis.category() : null,
            asOf, validUntil, withinValidity,
            impacted, List.copyOf(symbols), MindNewsArticleResolution.LIMITATIONS);
    }

    /** Uppercase, de-duplicated base symbols with any NSE "-EQ" suffix removed. */
    static List<String> baseSymbols(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s == null) continue;
            String v = s.trim().toUpperCase(Locale.ROOT);
            if (v.endsWith("-EQ")) v = v.substring(0, v.length() - 3);
            out.add(v);
        }
        return List.copyOf(out);
    }

    private MindNewsArticleResolution.SymbolResolution resolveSymbol(String base) {
        if (!BASE_SYMBOL.matcher(base).matches()) {
            return new MindNewsArticleResolution.SymbolResolution(base, INVALID_SYMBOL, null, null, null, 0);
        }
        List<Instrument> matches = instruments.activeNseCashEquitiesByBaseSymbol(base, MAX_MATCHES_CHECKED);
        if (matches.isEmpty()) {
            return new MindNewsArticleResolution.SymbolResolution(base, NOT_FOUND, null, null, null, 0);
        }
        if (matches.size() > 1) {
            return new MindNewsArticleResolution.SymbolResolution(base, AMBIGUOUS, null, null, null, matches.size());
        }
        Instrument only = matches.get(0);
        return new MindNewsArticleResolution.SymbolResolution(base, RESOLVED, only.id(),
            only.tradingSymbol(), only.exchange(), 1);
    }
}
