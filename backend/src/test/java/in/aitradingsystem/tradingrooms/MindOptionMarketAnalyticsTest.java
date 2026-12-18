package in.aitradingsystem.tradingrooms;
import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionMarketAnalyticsTest {
    private static final LocalDate TODAY=LocalDate.of(2026,12,18);
    private static final LocalDate EXPIRY=LocalDate.of(2026,12,22);

    private static UpstoxAnalyticsSource.FnoOptionQuote q(String key,long oi,long prev,double iv,double delta){
        return new UpstoxAnalyticsSource.FnoOptionQuote(key,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.valueOf(11),100,oi,prev,
            BigDecimal.valueOf(iv),BigDecimal.valueOf(delta),new BigDecimal("0.001"),new BigDecimal("-5"),new BigDecimal("8"));
    }
    private static UpstoxAnalyticsSource.FnoOptionStrike strike(LocalDate expiry,int k,double spot,long callOi,long putOi,double civ,double cd,double piv,double pd){
        return new UpstoxAnalyticsSource.FnoOptionStrike(expiry,FnoLongOptionCrossoverV1.UNDERLYING,BigDecimal.valueOf(k),BigDecimal.valueOf(spot),
            q("C"+k,callOi,callOi-10,civ,cd),q("P"+k,putOi,putOi+10,piv,pd));
    }
    private static UpstoxAnalyticsSource.OptionChainSnapshot chain(LocalDate expiry,double atmIv){
        var rows=new ArrayList<UpstoxAnalyticsSource.FnoOptionStrike>();
        rows.add(strike(expiry,23800,24000,100,900,atmIv+2,0.80,atmIv+4,-0.20));
        rows.add(strike(expiry,23900,24000,200,700,atmIv+1,0.65,atmIv+2,-0.35));
        rows.add(strike(expiry,24000,24000,500,500,atmIv,0.50,atmIv,-0.50));
        rows.add(strike(expiry,24100,24000,800,200,atmIv-1,0.30,atmIv+1,-0.70));
        rows.add(strike(expiry,24200,24000,1000,100,atmIv-2,0.25,atmIv+1,-0.75));
        return new UpstoxAnalyticsSource.OptionChainSnapshot("UPSTOX_ANALYTICS",Instant.parse("2026-12-18T05:00:00Z"),false,rows);
    }

    @Test void fullChainCoversEveryStrikeAndIsLabelledAsSuch(){
        var f=MindOptionMarketAnalytics.fullChain(chain(EXPIRY,14));
        assertEquals(5,f.strikes());assertEquals(5,f.strikesWithOi());
        assertEquals(2600,f.callOi());assertEquals(2400,f.putOi());
        assertEquals(0,f.pcr().compareTo(new BigDecimal("2400").divide(new BigDecimal("2600"),java.math.MathContext.DECIMAL64)));
        assertEquals(0,f.maxPain().compareTo(BigDecimal.valueOf(24000)));
        assertEquals(50L,f.callOiChange());assertEquals(-50L,f.putOiChange());
        assertEquals(0,f.maxCallOiStrike().compareTo(BigDecimal.valueOf(24200)));
        assertEquals(0,f.maxPutOiStrike().compareTo(BigDecimal.valueOf(23800)));
        assertEquals("FULL_CHAIN_COMPLETE",f.status());
        assertEquals("UNAVAILABLE",MindOptionMarketAnalytics.fullChain(null).status());
    }

    @Test void surfaceSliceGivesAtmIvAndTwentyFiveDeltaSkew(){
        var s=MindOptionMarketAnalytics.slice(chain(EXPIRY,14),TODAY);
        assertEquals(4,s.daysToExpiry());
        assertEquals(0,s.atmIv().compareTo(BigDecimal.valueOf(14)));
        // 25-delta call is 24200 (IV 12), 25-delta put nearest |0.25| is 23800 (IV 18): skew 6 vol points.
        assertEquals(0,s.skew25().compareTo(BigDecimal.valueOf(6)));
        assertEquals(5,s.points().size());
        var far=MindOptionMarketAnalytics.slice(chain(LocalDate.of(2026,12,29),12),TODAY);
        assertEquals("INVERTED",MindOptionMarketAnalytics.termStructure(List.of(s,far)));
        assertEquals("INSUFFICIENT_EXPIRIES",MindOptionMarketAnalytics.termStructure(List.of(s)));
    }

    @Test void expiryDayUsesTheObservedStraddleAsTheImpliedMove(){
        var e=MindOptionMarketAnalytics.expiryDay(TODAY,TODAY,BigDecimal.valueOf(24000),BigDecimal.valueOf(120));
        assertTrue(e.expiryDay());assertEquals(0,e.daysToExpiry());
        assertEquals(0,e.impliedMovePercent().compareTo(new BigDecimal("0.5")));
        assertEquals(0,e.expectedLow().compareTo(BigDecimal.valueOf(23880)));
        assertNull(MindOptionMarketAnalytics.expiryDay(EXPIRY,TODAY,null,BigDecimal.TEN).impliedMovePercent());
    }

    @Test void liquidityReportsMedianSpreadAndDepth(){
        var at=Instant.parse("2026-12-18T05:00:00Z");
        var leg=new CustomerPaperFnoMarketController.Leg("k","k","CE",65,new BigDecimal("0.05"),BigDecimal.valueOf(100),BigDecimal.valueOf(101),
            at,at,true,true,null,null,null,null,null,null,null,null,1000L,500L,700L,10L);
        var wide=new CustomerPaperFnoMarketController.Leg("w","w","PE",65,new BigDecimal("0.05"),BigDecimal.valueOf(10),BigDecimal.valueOf(12),
            at,at,true,false,null,null,null,null,null,null,null,null,1000L,100L,300L,10L);
        var l=MindOptionMarketAnalytics.liquidity(List.of(new CustomerPaperFnoMarketController.Strike(BigDecimal.TEN,leg,wide)));
        assertEquals(2,l.legs());assertEquals(1,l.paperEligible());
        assertTrue(l.medianSpreadBps().doubleValue()>1000,"upper median of two spreads is the wide one");
        assertEquals(500L,l.medianTopDepth());
        assertEquals("UNAVAILABLE",MindOptionMarketAnalytics.liquidity(List.of()).status());
    }

    @Test void ivIsComparedWithRealizedVolatilityOnlyWithEnoughCloses(){
        var closes=new ArrayList<Double>();
        for(int i=0;i<30;i++)closes.add(i%2==0?100.0:101.0);
        var v=MindOptionMarketAnalytics.volatility(closes,BigDecimal.valueOf(25),List.of());
        assertNotNull(v.realized20dPercent());
        assertEquals("IV_RICH",v.ivVersusRealized());
        assertEquals("INSUFFICIENT_DATA",v.ivTrend());
        var none=MindOptionMarketAnalytics.volatility(closes.subList(0,10),BigDecimal.valueOf(25),null);
        assertNull(none.realized20dPercent());assertEquals("UNAVAILABLE",none.ivVersusRealized());
    }
}
