package in.aitradingsystem.mind.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import in.aitradingsystem.instrument.Instrument;
import in.aitradingsystem.instrument.InstrumentMasterService;
import in.aitradingsystem.news.NewsService;
import in.aitradingsystem.news.NewsService.AnalysisView;
import in.aitradingsystem.news.NewsService.ArticleView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MindNewsArticleResolutionServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");
    private static final UUID ARTICLE = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static Instrument nse(long id, String symbol) {
        return new Instrument(id, "NSE_CM", "NSE", "2885", symbol, "NAME", "EQ", null, null, 1, null, null);
    }

    private static AnalysisView analysis(String status, List<String> symbols, String horizon) {
        return new AnalysisView(UUID.randomUUID(), status, "Headline", "Summary", "GEMINI", "m", "POSITIVE",
            new BigDecimal("0.5"), "EARNINGS", new BigDecimal("0.8"), new BigDecimal("0.7"), horizon,
            null, false, false, null, List.of(), symbols, "evidence", List.of(), null,
            NOW.minusSeconds(600), null, null, null, null, 0, NOW.minusSeconds(600));
    }

    private static ArticleView article(AnalysisView analysis, Instant publishedAt) {
        return new ArticleView(ARTICLE, "ECONOMIC_TIMES", "Headline", "https://et.example.test/a",
            "excerpt", publishedAt, publishedAt.plusSeconds(120), analysis);
    }

    private static MindNewsArticleResolutionService service(NewsService news, InstrumentMasterService instruments) {
        return new MindNewsArticleResolutionService(news, instruments, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void uniqueNseCashEquity_resolvesAndPreservesTiming() {
        NewsService news = mock(NewsService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.of(
            article(analysis("ANALYZED", List.of("RELIANCE"), "INTRADAY"), NOW.minusSeconds(3600))));
        when(instruments.activeNseCashEquitiesByBaseSymbol("RELIANCE", 3))
            .thenReturn(List.of(nse(42L, "RELIANCE-EQ")));

        MindNewsArticleResolution r = service(news, instruments).resolve(ARTICLE).orElseThrow();

        assertThat(r.contract()).isEqualTo("mind.news-article-resolution.v1");
        assertThat(r.symbols()).hasSize(1);
        assertThat(r.symbols().get(0).status()).isEqualTo(MindNewsArticleResolutionService.RESOLVED);
        assertThat(r.symbols().get(0).instrumentId()).isEqualTo(42L);
        assertThat(r.symbols().get(0).tradingSymbol()).isEqualTo("RELIANCE-EQ");
        assertThat(r.publishedAt()).isEqualTo(NOW.minusSeconds(3600));
        assertThat(r.analyzedAt()).isEqualTo(NOW.minusSeconds(600));
        assertThat(r.asOf()).isEqualTo(NOW);
        // INTRADAY validity is one day from publication: still inside the window at NOW.
        assertThat(r.validUntil()).isEqualTo(NOW.minusSeconds(3600).plusSeconds(86_400));
        assertThat(r.withinValidityAtAsOf()).isTrue();
    }

    @Test
    void noMatch_isNotFound_notGuessed() {
        NewsService news = mock(NewsService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.of(
            article(analysis("ANALYZED", List.of("NIFTY"), "INTRADAY"), NOW.minusSeconds(60))));
        when(instruments.activeNseCashEquitiesByBaseSymbol("NIFTY", 3)).thenReturn(List.of());

        MindNewsArticleResolution r = service(news, instruments).resolve(ARTICLE).orElseThrow();

        assertThat(r.symbols().get(0).status()).isEqualTo(MindNewsArticleResolutionService.NOT_FOUND);
        assertThat(r.symbols().get(0).instrumentId()).isNull();
    }

    @Test
    void multipleMatches_isAmbiguous_andNeverPicksOne() {
        NewsService news = mock(NewsService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.of(
            article(analysis("ANALYZED", List.of("ABC"), "INTRADAY"), NOW.minusSeconds(60))));
        when(instruments.activeNseCashEquitiesByBaseSymbol("ABC", 3))
            .thenReturn(List.of(nse(1L, "ABC-EQ"), nse(2L, "ABC-EQ")));

        MindNewsArticleResolution r = service(news, instruments).resolve(ARTICLE).orElseThrow();

        assertThat(r.symbols().get(0).status()).isEqualTo(MindNewsArticleResolutionService.AMBIGUOUS);
        assertThat(r.symbols().get(0).instrumentId()).isNull();
        assertThat(r.symbols().get(0).matchCount()).isEqualTo(2);
    }

    @Test
    void notDisplayable_returnsEmpty_soNoDisclosure() {
        NewsService news = mock(NewsService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.empty());

        assertThat(service(news, mock(InstrumentMasterService.class)).resolve(ARTICLE)).isEmpty();
    }

    @Test
    void unanalyzedArticle_hasNoSymbolResolutions() {
        NewsService news = mock(NewsService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.of(
            article(analysis("FAILED", List.of("RELIANCE"), "INTRADAY"), NOW.minusSeconds(60))));

        MindNewsArticleResolution r = service(news, instruments).resolve(ARTICLE).orElseThrow();

        assertThat(r.symbols()).isEmpty();
        assertThat(r.analysisStatus()).isEqualTo("FAILED");
        assertThat(r.analyzedAt()).isNull();
    }

    @Test
    void articleOlderThanValidity_isOutsideWindow() {
        NewsService news = mock(NewsService.class);
        InstrumentMasterService instruments = mock(InstrumentMasterService.class);
        when(news.findDisplayableArticle(ARTICLE)).thenReturn(Optional.of(
            article(analysis("ANALYZED", List.of("RELIANCE"), "INTRADAY"), NOW.minusSeconds(3 * 86_400))));
        when(instruments.activeNseCashEquitiesByBaseSymbol(anyString(), anyInt())).thenReturn(List.of());

        MindNewsArticleResolution r = service(news, instruments).resolve(ARTICLE).orElseThrow();

        assertThat(r.withinValidityAtAsOf()).isFalse();
    }

    @Test
    void baseSymbols_stripsEqSuffix_andDeduplicates() {
        assertThat(MindNewsArticleResolutionService.baseSymbols(List.of("reliance-eq", "RELIANCE", " tcs ")))
            .containsExactly("RELIANCE", "TCS");
    }
}
