package in.aitradingsystem.news;

import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.config.NewsProperties;
import in.aitradingsystem.news.analysis.NewsAnalysisParser;
import in.aitradingsystem.news.analysis.NewsAnalysisProvider;
import in.aitradingsystem.news.policy.NewsSourcePolicy;
import in.aitradingsystem.news.policy.NewsSourcePolicyService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NewsAnalysisReuseTest {
    @Test void acquiresGuardBeforeReadingAndReusesExistingAnalysisWithoutProviderCall() {
        var news=mock(NewsService.class);
        var policy=mock(NewsSourcePolicyService.class);
        var provider=mock(NewsAnalysisProvider.class);
        when(provider.name()).thenReturn("GEMINI");
        var service=new NewsAnalysisService(mock(JdbcClient.class),new ObjectMapper(),
                mock(NewsProperties.class),List.of(provider),mock(NewsAnalysisParser.class),news,policy);
        UUID id=UUID.randomUUID();
        var analysis=mock(NewsService.AnalysisView.class);
        when(analysis.status()).thenReturn("ANALYZED");
        var article=new NewsService.ArticleView(id,"source","headline","https://example.org",
                "excerpt",Instant.EPOCH,Instant.EPOCH,analysis);
        when(policy.permitted(eq("source"),eq(NewsSourcePolicy.Use.NLP_TRANSFER),any(Instant.class)))
                .thenReturn(true);
        when(news.findArticle(id)).thenAnswer(invocation -> {
            assertThrows(NewsAnalysisService.AnalysisInProgressException.class,() -> service.analyze(id,false));
            return Optional.of(article);
        });
        assertSame(analysis,service.analyze(id,false));
        verify(news,times(1)).findArticle(id);
        verify(provider,never()).complete(anyString(),anyString());
        // The in-flight guard must also be released on the cached-return path.
        assertSame(analysis,service.analyze(id,false));
        verify(news,times(2)).findArticle(id);
    }
}
