package in.aitradingsystem.tradingrooms;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

class MindOptionIntelligenceTest {
    static final Instant NOW=Instant.parse("2026-12-18T05:00:00Z");
    static final LocalDate EXPIRY=LocalDate.parse("2026-12-22");
    static BigDecimal n(String s){return new BigDecimal(s);}
    static CustomerPaperFnoMarketController.Leg leg(String id,String side,String delta,long depth,Instant time){
        return new CustomerPaperFnoMarketController.Leg(id,id,side,65,n("0.05"),n("100"),n("101"),
            time,time,true,true,n("100"),n("99"),100L,n("14"),n(delta),n("-5"),n("0.001"),n("2"),
            1000L,depth,depth,65L);
    }
    static CustomerPaperFnoMarketController.Strike row(int strike,String ce,String pe){
        return new CustomerPaperFnoMarketController.Strike(BigDecimal.valueOf(strike),
            leg("NSE_FO|C"+strike,"CE",ce,100,NOW),leg("NSE_FO|P"+strike,"PE",pe,100,NOW));
    }
    static List<CustomerPaperFnoMarketController.Strike> rows(){
        return List.of(row(21800,"0.85","-0.10"),row(21900,"0.75","-0.25"),row(22000,"0.50","-0.50"),
            row(22100,"0.25","-0.75"),row(22200,"0.10","-0.85"));
    }
    static FnoIvRankResearchService.IvContext context(int rank){
        return new FnoIvRankResearchService.IvContext(NOW,n("18"),BigDecimal.valueOf(rank),n("80"),220,"VERIFIED");
    }
    static CustomerPaperFnoMarketController.Market market(List<CustomerPaperFnoMarketController.Strike> rows,Instant retrieved){
        Map<String,CustomerPaperFnoMarketController.ChainSnapshotIndicator> ref=new HashMap<>();
        for(var r:rows){
            ref.put(r.call().instrumentKey(),new CustomerPaperFnoMarketController.ChainSnapshotIndicator(
                n("100"),n("99"),n("101"),100L,500L,80L,n("14"),r.call().delta(),n("-5"),n(".001"),n("2")));
            ref.put(r.put().instrumentKey(),new CustomerPaperFnoMarketController.ChainSnapshotIndicator(
                n("100"),n("99"),n("101"),200L,500L,190L,n("14"),r.put().delta(),n("-5"),n(".001"),n("2")));
        }
        return new CustomerPaperFnoMarketController.Market(FnoLongOptionCrossoverV1.UNDERLYING,EXPIRY,"UPSTOX_V3",
            "FRESH_QUOTES",retrieved,false,true,true,false,rows,n("22000"),ref);
    }
    @Test void chainStatisticsAreExplicitlySampledAndSeparateFromFreshIv(){
        var snapshot=MindOptionIntelligence.inspect(market(rows(),NOW),n("22000"),context(80),NOW);
        assertEquals(5,snapshot.completeOiStrikes());
        assertEquals(0,n("2").compareTo(snapshot.sampledPcr()));
        assertEquals(0,n("14").compareTo(snapshot.atmIv()));
        assertEquals(0,n("201").compareTo(snapshot.atmStraddleMid()));
        assertEquals(100L,snapshot.callOiChange());
        assertEquals(50L,snapshot.putOiChange());
        assertNotNull(snapshot.sampledMaxPain());
        assertFalse(snapshot.liveMoney());
        var stale=MindOptionIntelligence.inspect(market(rows(),NOW.minusSeconds(61)),n("22000"),context(80),NOW);
        assertNull(stale.sampledPcr());assertNull(stale.sampledMaxPain());assertNotNull(stale.atmIv());
    }
    @Test void shortPremiumRequiresVerifiedRankAndProtectiveCondorUsesActualDeltaStrikes(){
        assertEquals(0,MindOptionIntelligence.scoreContext("strategy.STR-195",null));
        assertEquals(0,MindOptionIntelligence.scoreContext("strategy.STR-195",context(29)));
        assertTrue(MindOptionIntelligence.scoreContext("strategy.STR-195",context(80))>0);
        var parts=FnoBasketPlan.selectIntelligent("strategy.STR-196",rows(),n("22000"),NOW);
        assertEquals(List.of(n("21800"),n("21900"),n("22100"),n("22200")),parts.stream().map(FnoBasketPlan.Part::strike).toList());
        var snapshot=MindOptionIntelligence.inspect(market(rows(),NOW),n("22000"),context(80),NOW);
        assertTrue(MindOptionIntelligence.qualify("strategy.STR-196",parts,NOW,snapshot,null).eligible());
        assertEquals("OPTIONS_TERM_STRUCTURE_UNAVAILABLE",MindOptionIntelligence.qualify("strategy.STR-199",parts,NOW,snapshot,null).reason());
        assertTrue(FnoBasketPlan.selectIntelligent("strategy.STR-196",rows(),n("22000"),NOW.plusSeconds(16)).isEmpty());
    }
    @Test void rejectInsufficientDepthAndStaleGreeksRatherThanInventingObservations(){
        var part=new FnoBasketPlan.Part(leg("NSE_FO|1","CE","0.50",64,NOW),n("22000"),1);
        assertEquals("OPTIONS_INSUFFICIENT_QUOTE_DEPTH",MindOptionIntelligence.qualify("strategy.STR-181",List.of(part),NOW,null,null).reason());
        assertEquals("OPTIONS_LEG_LIQUIDITY_UNAVAILABLE",MindOptionIntelligence.qualify("strategy.STR-181",List.of(part),NOW.plusSeconds(16),null,null).reason());
        var one=new FnoBasketPlan.Part(leg("NSE_FO|2","CE","0.60",100,NOW),n("22000"),1);
        var two=new FnoBasketPlan.Part(leg("NSE_FO|3","PE","-0.10",100,NOW),n("22000"),1);
        assertEquals("OPTIONS_NEUTRAL_DELTA_LIMIT",MindOptionIntelligence.qualify("strategy.STR-192",List.of(one,two),NOW,null,null).reason());
    }
    @Test void performanceIsBoundedAndCannotOverrideEligibilityOrStarveExploration(){
        assertEquals(0,MindOptionBasketService.performanceAdjustment(Collections.nCopies(19,1.0)));
        assertEquals(10,MindOptionBasketService.performanceAdjustment(Collections.nCopies(20,1.0)));
        assertEquals(-10,MindOptionBasketService.performanceAdjustment(Collections.nCopies(20,-1.0)));
        var a=new MindOptionBasketService.Signal("a",NOW,n("22000"));
        var b=new MindOptionBasketService.Signal("b",NOW,n("22000"));
        var c=new MindOptionBasketService.Signal("c",NOW,n("22000"));
        var scores=Map.of("a",70,"b",50,"c",0);
        assertEquals(a,MindOptionBasketService.rankedCandidate(List.of(a,b,c),Set.of(),scores,Instant.EPOCH));
        assertEquals(b,MindOptionBasketService.rankedCandidate(List.of(a,b,c),Set.of(),scores,Instant.EPOCH.plusSeconds(60)));
        assertNull(MindOptionBasketService.rankedCandidate(List.of(a,b,c),Set.of("a","b"),scores,NOW));
        assertTrue(MindOptionBasketService.trailingExit(10000,1200,700));
        assertFalse(MindOptionBasketService.trailingExit(10000,900,0));
        assertFalse(MindOptionBasketService.trailingExit(10000,1500,1100));
    }
}
