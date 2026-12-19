package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.mockito.Mockito.*;

class MindOptionAnalysisSchedulerTest {
    private final CustomerMindFnoResearchController evaluator=mock(CustomerMindFnoResearchController.class);
    private final MarketSessionCalendar calendar=mock(MarketSessionCalendar.class);
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final Instant now=Instant.parse("2026-12-18T04:00:00Z");
    private final MindOptionAnalysisScheduler scheduler=new MindOptionAnalysisScheduler(evaluator,calendar,jdbc,Clock.fixed(now,ZoneOffset.UTC));
    @Test void closedSessionDoesNotEvaluateOrWrite() {
        scheduler.analyze();
        verifyNoInteractions(evaluator,jdbc);
    }
    @Test void bothHorizonsAreEvaluatedEvenWhenSourcesAreUnavailable() {
        when(calendar.isInsideFnoSession(now)).thenReturn(true);
        when(evaluator.inspectForAnalysis(anyBoolean())).thenThrow(new IllegalStateException("test"));
        scheduler.analyze();
        verify(evaluator).inspectForAnalysis(true);
        verify(evaluator).inspectForAnalysis(false);
    }
}
