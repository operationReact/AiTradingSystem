package in.aitradingsystem.tradingrooms;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

class MindOptionExpiryIntelligenceTest {
    private final LocalDate today=LocalDate.of(2026,12,22);
    private static BigDecimal n(String s){return new BigDecimal(s);}
    @Test void listDatesRatherThanGuessingExchangeWeekday(){
        var listed=Arrays.asList(today.plusDays(35),today,null,today.plusDays(2),today.plusDays(7),
            today.minusDays(1),today.plusDays(46),today.plusDays(7));
        assertEquals(List.of(today,today.plusDays(2),today.plusDays(7),today.plusDays(35)),
            MindOptionExpiryIntelligence.shortlist(listed,today,true,false));
        assertEquals(List.of(today.plusDays(7),today.plusDays(35)),
            MindOptionExpiryIntelligence.shortlist(listed,today,false,false));
        assertEquals(List.of(today.plusDays(2),today.plusDays(7),today.plusDays(35)),
            MindOptionExpiryIntelligence.shortlist(listed,today,true,true));
    }
    @Test void boundedShortlistPreservesNearAndFarDates(){
        var listed=java.util.stream.IntStream.rangeClosed(0,45).mapToObj(today::plusDays).toList();
        var dates=MindOptionExpiryIntelligence.shortlist(listed,today,true,false);
        assertEquals(8,dates.size());assertEquals(today,dates.getFirst());
        assertEquals(today.plusDays(45),dates.getLast());
    }
    @Test void crossExpiryNeverUsesSameDayOrInventsPairs(){
        var dates=List.of(today,today.plusDays(7),today.plusDays(35));
        assertEquals(List.of(new MindOptionExpiryIntelligence.Tenor(today.plusDays(7),today.plusDays(35))),
            MindOptionExpiryIntelligence.tenors(dates,today,true));
        assertEquals(3,MindOptionExpiryIntelligence.tenors(dates,today,false).size());
        assertEquals(3,MindOptionExpiryIntelligence.tenors(List.of(today.plusDays(1),today.plusDays(7),today.plusDays(35)),today,true).size());
    }
    @Test void lowerRelativeFrictionBeatsNearestExpiryAndNominalPrice(){
        var near=new MindOptionExpiryIntelligence.Tenor(today,null);
        var far=new MindOptionExpiryIntelligence.Tenor(today.plusDays(28),null);
        var a=new MindOptionExpiryIntelligence.Ranked<>(near,new MindOptionExpiryIntelligence.Quality(n(".04"),n("10")),"near");
        var b=new MindOptionExpiryIntelligence.Ranked<>(far,new MindOptionExpiryIntelligence.Quality(n(".01"),n("2")),"far");
        assertEquals("far",List.of(a,b).stream().min(MindOptionExpiryIntelligence.ranking(true)).orElseThrow().value());
        var c=new MindOptionExpiryIntelligence.Ranked<>(near,new MindOptionExpiryIntelligence.Quality(n(".01"),n("1")),"thin");
        assertEquals("far",List.of(b,c).stream().min(MindOptionExpiryIntelligence.ranking(false)).orElseThrow().value());
        var d=new MindOptionExpiryIntelligence.Ranked<>(near,b.quality(),"near");
        assertEquals("near",List.of(b,d).stream().min(MindOptionExpiryIntelligence.ranking(true)).orElseThrow().value());
        assertEquals("far",List.of(b,d).stream().min(MindOptionExpiryIntelligence.ranking(false)).orElseThrow().value());
    }
    @Test void qualityUsesRealLegQuantityAndBookSide(){
        var leg=new CustomerPaperFnoMarketController.Leg("k","k","CE",65,n(".05"),n("99"),n("101"),
            Instant.EPOCH,Instant.EPOCH,true,true,n("100"),n("99"),100L,n("14"),n(".5"),n("-5"),n(".001"),n("2"),
            1000L,130L,260L,65L);
        var buy=MindOptionExpiryIntelligence.quality(List.of(new FnoBasketPlan.Part(leg,n("22000"),2)));
        var sell=MindOptionExpiryIntelligence.quality(List.of(new FnoBasketPlan.Part(leg,n("22000"),-2)));
        assertEquals(0,n(".02").compareTo(buy.relativeSpread()));
        assertEquals(0,n("2").compareTo(buy.depthCoverage()));
        assertEquals(0,n("1").compareTo(sell.depthCoverage()));
    }
}
