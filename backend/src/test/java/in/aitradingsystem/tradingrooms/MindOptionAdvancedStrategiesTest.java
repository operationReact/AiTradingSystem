package in.aitradingsystem.tradingrooms;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionAdvancedStrategiesTest {
    private static CustomerPaperFnoMarketController.Leg leg(String key,String side){
        return new CustomerPaperFnoMarketController.Leg(key,key,side,65,BigDecimal.valueOf(.05),
            BigDecimal.TEN,BigDecimal.valueOf(11),null,null,true,true,null,null,null,null,null,null,null,null);
    }
    private static List<CustomerPaperFnoMarketController.Strike> chain(String prefix){
        var rows=new ArrayList<CustomerPaperFnoMarketController.Strike>();
        for(int strike=80;strike<=120;strike+=10)rows.add(new CustomerPaperFnoMarketController.Strike(
            BigDecimal.valueOf(strike),leg(prefix+strike+"CE","CE"),leg(prefix+strike+"PE","PE")));
        return rows;
    }
    private static List<FnoBasketPayoff.Leg> payoffLegs(List<FnoBasketPlan.Part> parts){
        return parts.stream().map(p->new FnoBasketPayoff.Leg(p.leg().instrumentKey(),p.leg().side(),p.strike(),
            p.lots()*p.leg().lotSize(),p.leg().bid(),p.leg().ask())).toList();
    }

    @Test void brokenWingButterfliesSkipOneWingStrikeAndStayBounded(){
        var call=FnoBasketPlan.select("experimental.CALL_BROKEN_WING_BUTTERFLY",chain("n"),BigDecimal.valueOf(100));
        var put=FnoBasketPlan.select("experimental.PUT_BROKEN_WING_BUTTERFLY",chain("n"),BigDecimal.valueOf(100));
        assertEquals(List.of(1,-2,1),call.stream().map(FnoBasketPlan.Part::lots).toList());
        assertEquals(List.of(90,100,120),call.stream().map(p->p.strike().intValue()).toList());
        assertEquals(List.of(80,100,110),put.stream().map(p->p.strike().intValue()).toList());
        assertTrue(call.stream().allMatch(p->"CE".equals(p.leg().side())));
        assertTrue(put.stream().allMatch(p->"PE".equals(p.leg().side())));
        assertTrue(FnoBasketPayoff.maxLoss(payoffLegs(call))>0);
        assertTrue(FnoBasketPayoff.maxLoss(payoffLegs(put))>0);
    }

    @Test void putRatioIsBuiltButItsTailRiskIsFullyCounted(){
        var ratio=FnoBasketPlan.select("strategy.STR-191",chain("n"),BigDecimal.valueOf(100));
        assertEquals(List.of(1,-2),ratio.stream().map(FnoBasketPlan.Part::lots).toList());
        long risk=FnoBasketPayoff.maxLoss(payoffLegs(ratio));
        // Spot at zero: +100 - 2*90 = -80 points on 65 units (Rs 5,200) less the entry credit.
        assertTrue(risk>=400000L,"tail loss must be reserved, got "+risk);
        var wallet=new MindOptionBasketService.Wallet(1000000,1000000,false,"INTRADAY");
        assertTrue(risk>MindOptionBasketService.riskBudget(wallet,0),"a Rs 10,000 room cannot afford the tail");
    }

    @Test void callRatioRemainsUnboundedButHasSeparateMarginGatedStressModel(){
        var legs=List.of(new FnoBasketPayoff.Leg("a","CE",BigDecimal.valueOf(100),65,BigDecimal.TEN,BigDecimal.valueOf(11)),
            new FnoBasketPayoff.Leg("b","CE",BigDecimal.valueOf(110),-130,BigDecimal.TEN,BigDecimal.valueOf(11)));
        var e=assertThrows(IllegalArgumentException.class,()->FnoBasketPayoff.maxLoss(legs));
        assertEquals("UNBOUNDED_CALL_RISK",e.getMessage());
        assertTrue(MindOptionBasketService.marginStrategy("strategy.STR-190"));
        var ratio=FnoBasketPlan.select("strategy.STR-190",chain("n"),BigDecimal.valueOf(100));
        assertEquals(List.of(1,-2),ratio.stream().map(FnoBasketPlan.Part::lots).toList());
        assertTrue(FnoBasketPayoff.callRatioStressReserve(legs,BigDecimal.valueOf(200))>FnoBasketPayoff.callRatioStressReserve(legs,BigDecimal.valueOf(100)));
        assertEquals(0,MindOptionIntelligence.scoreContext("strategy.STR-190",null));
    }

    @Test void catalogueMatchesWhatTheBasketPlannerCanActuallyBuild(){
        var near=chain("near");var far=chain("far");
        for(var entry:MindOptionStrategyCatalog.ENTRIES){
            var id=entry.strategyId();
            var parts=MindOptionIvRankExecution.ID.equals(id)?MindOptionIvRankExecution.select(MindOptionIvRankExecution.LOW,near,BigDecimal.valueOf(100),Instant.parse("2026-12-01T05:00:00Z")):MindOptionBasketService.crossExpiry(id)
                ?FnoBasketPlan.crossExpiry(id,near,far,BigDecimal.valueOf(100))
                :FnoBasketPlan.select(id,near,BigDecimal.valueOf(100));
            if(MindOptionStrategyCatalog.BLOCKED.equals(entry.status())){
                assertTrue(parts.isEmpty(),id+" is marked not executable but the planner builds it");
                assertNotNull(entry.reason(),id);
            }else assertFalse(parts.isEmpty(),id+" is marked connected but the planner cannot build it");
        }
        assertEquals(MindOptionStrategyCatalog.ENTRIES.size(),
            MindOptionStrategyCatalog.ENTRIES.stream().map(MindOptionStrategyCatalog.Entry::strategyId).distinct().count());
    }

    @Test void putRatioNeedsVerifiedHighIvRankWhileBrokenWingsDoNot(){
        assertEquals(0,MindOptionIntelligence.scoreContext("strategy.STR-191",null));
        assertTrue(MindOptionIntelligence.scoreContext("experimental.CALL_BROKEN_WING_BUTTERFLY",null)>0);
        assertTrue(MindOptionIntelligence.scoreContext("experimental.PUT_BROKEN_WING_BUTTERFLY",null)>0);
    }

    @Test void analyticsReportDrawdownProfitFactorAndRefuseEarlyConclusions(){
        var t=Instant.parse("2026-12-01T05:00:00Z");
        var rows=List.of(
            new MindOptionStrategyAnalytics.Outcome("s",1000,10000,40,t),
            new MindOptionStrategyAnalytics.Outcome("s",-500,10000,40,t.plusSeconds(60)),
            new MindOptionStrategyAnalytics.Outcome("s",-700,10000,40,t.plusSeconds(120)),
            new MindOptionStrategyAnalytics.Outcome("s",2000,10000,40,t.plusSeconds(180)),
            new MindOptionStrategyAnalytics.Outcome("other",0,0,0,t));
        var all=MindOptionStrategyAnalytics.compute(rows);
        assertEquals(List.of("other","s"),all.stream().map(MindOptionStrategyAnalytics.Metrics::strategyId).toList());
        var m=all.get(1);
        assertEquals(4,m.closed());assertEquals(2,m.wins());assertEquals(2,m.losses());
        assertEquals(1800,m.netPnlPaise());assertEquals(160,m.feesPaise());
        assertEquals(0.5,m.winRate(),1e-9);
        assertEquals(3000.0/1200.0,m.profitFactor(),1e-9);
        assertEquals(450,m.expectancyPaise());
        assertEquals(1200,m.maxDrawdownPaise());
        assertNotNull(m.perTradeSharpe());
        assertEquals("EXPLORING_INSUFFICIENT_SAMPLE",m.sampleStatus());
        assertFalse(m.liveMoney());
        var flat=all.get(0);
        assertNull(flat.profitFactor());assertNull(flat.meanReturnOnLocked());
    }

    @Test void sampleOnlyBecomesReviewableAtTheMinimum(){
        var t=Instant.parse("2026-12-01T05:00:00Z");
        var rows=new ArrayList<MindOptionStrategyAnalytics.Outcome>();
        for(int i=0;i<MindOptionStrategyAnalytics.MIN_SAMPLE;i++)
            rows.add(new MindOptionStrategyAnalytics.Outcome("s",i%2==0?100:-50,1000,1,t.plusSeconds(i)));
        assertEquals("EXPLORING_INSUFFICIENT_SAMPLE",MindOptionStrategyAnalytics.compute(rows.subList(0,29)).getFirst().sampleStatus());
        assertEquals("SAMPLE_SUFFICIENT_FOR_REVIEW",MindOptionStrategyAnalytics.compute(rows).getFirst().sampleStatus());
    }

    @Test void volatilityHelpersReturnNothingWithoutEnoughRealData(){
        assertNull(MindOptionVolatility.realizedVolatilityPercent(List.of(100.0,101.0),252));
        var flat=Collections.nCopies(25,100.0);
        assertEquals(0.0,MindOptionVolatility.realizedVolatilityPercent(flat,252),1e-12);
        var alternating=new ArrayList<Double>();
        for(int i=0;i<25;i++)alternating.add(i%2==0?100.0:101.0);
        double rv=MindOptionVolatility.realizedVolatilityPercent(alternating,252);
        assertTrue(rv>14&&rv<17,"about 1% daily moves annualize near 15.9%, got "+rv);
        assertEquals(5.0,MindOptionVolatility.ivPremium(20.0,15.0),1e-12);
        assertNull(MindOptionVolatility.ivPremium(null,15.0));
        var iv=new ArrayList<>(Collections.nCopies(9,15.0));
        assertEquals("INSUFFICIENT_DATA",MindOptionVolatility.ivTrend(iv));
        iv.add(17.0);assertEquals("EXPANDING",MindOptionVolatility.ivTrend(iv));
        iv.set(9,13.0);assertEquals("CONTRACTING",MindOptionVolatility.ivTrend(iv));
        iv.set(9,15.5);assertEquals("STABLE",MindOptionVolatility.ivTrend(iv));
    }
}
