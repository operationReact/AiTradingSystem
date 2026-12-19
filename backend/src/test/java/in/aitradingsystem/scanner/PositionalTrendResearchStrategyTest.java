package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PositionalTrendResearchStrategyTest {
    private final Instant at=Instant.parse("2026-12-18T10:00:00Z");
    private ScanContext context(int count,boolean rising,String interval){
        UUID catalogue=UUID.randomUUID();
        List<MarketCandle> rows=IntStream.range(0,count).mapToObj(i->{
            var price=BigDecimal.valueOf(rising?100+i:500-i);
            var date=at.minusSeconds((count-i)*86400L);
            return new MarketCandle(i+1,1,"NSE","TEST-EQ","1",catalogue,interval,date,price,
                price.add(BigDecimal.ONE),price.subtract(BigDecimal.ONE),price,1000,"TEST",date.plusSeconds(1));
        }).toList();
        return new ScanContext(1,"TEST-EQ","NSE",interval,at,rows);
    }
    @Test void positiveTrendHasExplicitReasonsAndValidLevels(){
        var strategy=new PositionalTrendResearchStrategy();
        assertEquals(TradingStyle.POSITIONAL,strategy.descriptor().tradingStyle());
        var candidate=strategy.evaluate(context(201,true,"ONE_DAY")).orElseThrow();
        assertTrue(candidate.reasons().contains("SMA50_ABOVE_SMA200"));
        assertTrue(candidate.suggestedStop().compareTo(candidate.referencePrice())<0);
    }
    @Test void declinesInsufficientHistoryWrongIntervalAndFallingTrend(){
        var strategy=new PositionalTrendResearchStrategy();
        assertTrue(strategy.evaluate(context(200,true,"ONE_DAY")).isEmpty());
        assertTrue(strategy.evaluate(context(201,true,"FIVE_MINUTE")).isEmpty());
        assertTrue(strategy.evaluate(context(201,false,"ONE_DAY")).isEmpty());
    }
}
