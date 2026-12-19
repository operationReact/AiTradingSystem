package in.aitradingsystem.marketdata;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
class MarketIndexDailyCloseCacheTest {
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private static MarketSession session(int day){
        var d=LocalDate.of(2026,12,day);
        return new MarketSession(d,d.atTime(9,15).atZone(IST),d.atTime(15,30).atZone(IST),true);
    }
    private static HistoricalCandleParser.CandleValues bar(MarketSession s,String close){
        var p=new BigDecimal(close);
        return new HistoricalCandleParser.CandleValues(s.tradeDate().atStartOfDay(IST).toInstant(),p,p,p,p,0);
    }
    @Test void requiresBothExactCompletedSessionsAndHandlesMidnightConvention(){
        var friday=session(18);var thursday=session(17);
        var index=new MarketOverviewRepository.IndexDefinition("NIFTY50","Nifty 50","99926000");
        var close=MarketIndexDailyCloseCache.build(index,List.of(bar(friday,"25000"),bar(thursday,"24500")),friday,thursday).orElseThrow();
        assertThat(close.exchangeAt()).isEqualTo(friday.close().toInstant());
        assertThat(close.changePct()).isEqualByComparingTo("2.04");
        assertThat(close.source()).isEqualTo("ANGEL_ONE_INDEX_DAILY_CLOSE");
        assertThat(MarketIndexDailyCloseCache.build(index,List.of(bar(thursday,"24500"),bar(session(16),"24000")),friday,thursday)).isEmpty();
    }
}
