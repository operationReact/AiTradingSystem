package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Forward-only bounded structures for verified constant-tenor reversal evidence. */
final class MindOptionIvRankExecution {
    private MindOptionIvRankExecution(){}
    static final String ID="strategy.STR-201", HIGH="IV_HIGH_PULLBACK", LOW="IV_LOW_REBOUND";
    static String regime(FnoIvRankResearchService.IvContext c,Instant now){
        if(c==null||now==null||c.asOf()==null||c.asOf().isAfter(now)||c.asOf().isBefore(now.minusSeconds(180))
            ||c.rank()==null||c.sessions()<200||c.currentIv()==null||c.currentIv().signum()<=0)return null;
        if("IV_RANK_HIGH_IV_PULLBACK_RESEARCH_ONLY".equals(c.reason())&&c.rank().compareTo(BigDecimal.valueOf(80))>=0
            &&c.rank().compareTo(BigDecimal.valueOf(100))<=0)return HIGH;
        if("IV_RANK_LOW_IV_REBOUND_RESEARCH_ONLY".equals(c.reason())&&c.rank().signum()>=0
            &&c.rank().compareTo(BigDecimal.valueOf(20))<=0)return LOW;
        return null;
    }
    static List<FnoBasketPlan.Part> select(String regime,List<CustomerPaperFnoMarketController.Strike> rows,BigDecimal anchor,Instant now){
        if(HIGH.equals(regime))return FnoBasketPlan.selectIntelligent("strategy.STR-196",rows,anchor,now);
        if(LOW.equals(regime))return FnoBasketPlan.select("strategy.STR-192",rows,anchor);
        return List.of();
    }
    /** Verify the persisted plan still matches the current reversal; never switch it to another structure. */
    static boolean matches(String regime,List<FnoBasketPlan.Part> parts){
        if(parts==null||parts.stream().anyMatch(p->p==null||p.leg()==null||p.strike()==null))return false;
        if(LOW.equals(regime))return parts.size()==2&&parts.stream().allMatch(p->p.lots()==1)
            &&!parts.get(0).leg().side().equals(parts.get(1).leg().side())
            &&parts.get(0).strike().compareTo(parts.get(1).strike())==0;
        if(!HIGH.equals(regime)||parts.size()!=4)return false;
        var calls=parts.stream().filter(p->"CE".equals(p.leg().side())).toList();
        var puts=parts.stream().filter(p->"PE".equals(p.leg().side())).toList();
        if(calls.size()!=2||puts.size()!=2)return false;
        var longCall=calls.stream().filter(p->p.lots()==1).findFirst().orElse(null);
        var shortCall=calls.stream().filter(p->p.lots()==-1).findFirst().orElse(null);
        var longPut=puts.stream().filter(p->p.lots()==1).findFirst().orElse(null);
        var shortPut=puts.stream().filter(p->p.lots()==-1).findFirst().orElse(null);
        return longCall!=null&&shortCall!=null&&longPut!=null&&shortPut!=null
            &&longPut.strike().compareTo(shortPut.strike())<0&&shortPut.strike().compareTo(shortCall.strike())<0
            &&shortCall.strike().compareTo(longCall.strike())<0;
    }
}
