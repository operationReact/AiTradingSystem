package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.*;

/** Bounded selection of actual listed dates, not an assumed exchange expiry weekday. */
final class MindOptionExpiryIntelligence {
    private static final int MAX_DATES=8;
    private static final MathContext MC=MathContext.DECIMAL64;
    private MindOptionExpiryIntelligence(){}

    record Tenor(LocalDate near,LocalDate far){}
    record Quality(BigDecimal relativeSpread,BigDecimal depthCoverage){}
    record Ranked<T>(Tenor tenor,Quality quality,T value){}

    static List<LocalDate> shortlist(List<LocalDate> listed,LocalDate today,boolean intraday,boolean stock){
        var dates=listed.stream().filter(Objects::nonNull)
            .filter(d->!d.isBefore(today.plusDays(intraday?(stock?2:0):3))&&!d.isAfter(today.plusDays(45)))
            .distinct().sorted().toList();
        if(dates.size()<=MAX_DATES)return dates;
        // Preserve near and distant expiries, with coverage across the entire horizon.
        var selected=new TreeSet<LocalDate>();
        for(int i=0;i<MAX_DATES;i++)selected.add(dates.get(i*(dates.size()-1)/(MAX_DATES-1)));
        return List.copyOf(selected);
    }
    static List<Tenor> tenors(List<LocalDate> dates,LocalDate today,boolean cross){
        var eligible=dates.stream().filter(d->!cross||d.isAfter(today)).toList();
        var result=new ArrayList<Tenor>();
        for(int i=0;i<eligible.size();i++){
            if(!cross)result.add(new Tenor(eligible.get(i),null));
            else for(int j=i+1;j<eligible.size();j++)result.add(new Tenor(eligible.get(i),eligible.get(j)));
        }
        return List.copyOf(result);
    }
    // Compare proportional full-spread friction across all legs, weighted by units;
    // price level alone is not a measure of attractiveness. Only qualified legs enter.
    static Quality quality(List<FnoBasketPlan.Part> parts){
        BigDecimal spread=BigDecimal.ZERO,gross=BigDecimal.ZERO,depth=null;
        for(var part:parts){
            var leg=part.leg();
            var units=BigDecimal.valueOf(Math.abs((long)part.lots()*leg.lotSize()));
            spread=spread.add(leg.ask().subtract(leg.bid()).multiply(units));
            gross=gross.add(leg.ask().add(leg.bid()).multiply(units).divide(BigDecimal.valueOf(2),MC));
            var coverage=BigDecimal.valueOf(part.lots()>0?leg.askQuantity():leg.bidQuantity()).divide(units,MC);
            depth=depth==null?coverage:depth.min(coverage);
        }
        return new Quality(spread.divide(gross,MC),Objects.requireNonNull(depth));
    }
    static <T> Comparator<Ranked<T>> ranking(boolean intraday){
        return Comparator.<Ranked<T>,BigDecimal>comparing(c->c.quality().relativeSpread())
            .thenComparing(c->c.quality().depthCoverage(),Comparator.reverseOrder())
            .thenComparing(c->c.tenor().near(),intraday?Comparator.<LocalDate>naturalOrder():Comparator.<LocalDate>reverseOrder())
            .thenComparing(c->c.tenor().far(),Comparator.nullsFirst(Comparator.naturalOrder()));
    }
}
