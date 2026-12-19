package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketSessionCalendar;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Analysis runs in the server, regardless of which screen or execution destination is open.
 * Only derived observations and abstentions are retained. No wallet or order service is injected. */
@Component
@ConditionalOnProperty(name="app.mind.option-analysis.enabled",havingValue="true",matchIfMissing=true)
public final class MindOptionAnalysisScheduler {
    private final CustomerMindFnoResearchController research;
    private final MarketSessionCalendar calendar;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public MindOptionAnalysisScheduler(CustomerMindFnoResearchController research,
            MarketSessionCalendar calendar,JdbcTemplate jdbc,Clock clock) {
        this.research=research;this.calendar=calendar;this.jdbc=jdbc;this.clock=clock;
    }
    @Scheduled(fixedDelayString="${app.mind.option-analysis.interval-ms:60000}",
        initialDelayString="${app.mind.option-analysis.initial-delay-ms:30000}")
    public void analyze() {
        Instant start=clock.instant();
        if(!calendar.isInsideFnoSession(start))return;
        Instant cycle=start.truncatedTo(ChronoUnit.MINUTES);
        evaluate("INTRADAY",true,cycle);
        if(calendar.isInsideFnoSession(clock.instant()))evaluate("POSITIONAL",false,cycle);
    }
    private void evaluate(String horizon,boolean intraday,Instant cycle) {
        CustomerMindFnoResearchController.FnoResearch result;
        try {
            result=research.inspectForAnalysis(intraday);
        } catch(RuntimeException unavailable) {
            // Expected data/source failure stays an explicit abstention. Do not persist exception text.
            write(horizon,cycle,clock.instant(),"BLOCKED","NO_TRADE","ANALYSIS_SOURCE_UNAVAILABLE",null,null,0,null);
            return;
        }
        write(horizon,cycle,result.evaluatedAt(),result.status(),result.signal(),result.reasonCode(),
            result.strategyId(),result.candleSource(),result.completedCandles(),result.latestCompletedCloseAt());
    }
    private void write(String horizon,Instant cycle,Instant at,String status,String signal,String reason,
            String strategy,String source,int bars,Instant bar) {
        jdbc.update("""
            INSERT INTO mind_option_analysis_receipt
              (horizon,cycle_at,evaluated_at,underlying,status,signal,reason_code,strategy_id,candle_source,completed_bars,bar_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (horizon,cycle_at) DO NOTHING
            """,horizon,Timestamp.from(cycle),Timestamp.from(at),"NSE_INDEX|Nifty 50",
            status,signal,reason,strategy,source,bars,bar==null?null:Timestamp.from(bar));
    }
}
