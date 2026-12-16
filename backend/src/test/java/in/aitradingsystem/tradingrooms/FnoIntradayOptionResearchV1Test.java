package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FnoIntradayOptionResearchV1Test {
    private static final Instant OPEN=Instant.parse("2026-12-17T03:45:00Z");
    private static List<UpstoxAnalyticsSource.Candle> bars(int count){
        var rows=new ArrayList<UpstoxAnalyticsSource.Candle>();
        for(int i=0;i<count;i++){
            var price=BigDecimal.valueOf(i>=34?101:100);
            rows.add(new UpstoxAnalyticsSource.Candle(OPEN.plusSeconds(i*300L),price,price,price,price,0,0));
        }
        return rows;
    }
    @Test void completedOnlyAndFreshCross(){
        Instant now=OPEN.plusSeconds(35*300L+20);
        var completed=FnoIntradayOptionResearchV1.completed(bars(36),now,now);
        assertEquals(35,completed.size());
        var decision=FnoLongOptionCrossoverV1.evaluate(FnoLongOptionCrossoverV1.UNDERLYING,true,completed,now);
        assertEquals(FnoLongOptionCrossoverV1.Status.RESEARCH_CANDIDATE,decision.status());
        assertEquals("CE",decision.optionType());
        assertFalse(decision.executable());
    }
    @Test void rejectsGapsAndStaleOrFutureData(){
        Instant now=OPEN.plusSeconds(35*300L+20);
        var missing=bars(36);
        missing.remove(10);
        assertTrue(FnoIntradayOptionResearchV1.completed(missing,now,now).isEmpty());
        assertTrue(FnoIntradayOptionResearchV1.completed(bars(34),now,now).isEmpty());
        assertTrue(FnoIntradayOptionResearchV1.completed(bars(36),now,now.minusSeconds(1)).isEmpty());
        assertFalse(FnoIntradayOptionResearchV1.freshClose(OPEN,now));
        assertFalse(FnoIntradayOptionResearchV1.freshClose(now.plusSeconds(1),now));
    }
}
