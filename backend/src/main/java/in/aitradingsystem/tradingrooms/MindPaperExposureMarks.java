package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.marketdata.MarketLastTickStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Conservative cash-equity marks for existing PAPER holdings. Missing or stale
 * marks are explicit blockers; historical cost never masquerades as current value.
 */
public final class MindPaperExposureMarks {
    private MindPaperExposureMarks(){}
    public record Marked(long instrumentId,BigDecimal costInr,BigDecimal valueInr){}
    public record Report(List<Marked> positions,List<String> blockers,BigDecimal grossInr){
        public Report {positions=List.copyOf(positions);blockers=List.copyOf(blockers);}
    }
    static Report mark(List<MindPaperAllocationPreviewService.Holding> holdings,
            Map<Long,MarketLastTickStore.LastTick> ticks,Instant at,int maxAgeSeconds){
        if(maxAgeSeconds<1||at==null)throw new IllegalArgumentException("Invalid mark freshness policy");
        var positions=new ArrayList<Marked>();
        var blockers=new ArrayList<String>();
        var seen=new HashSet<Long>();
        BigDecimal gross=BigDecimal.ZERO;
        for(var h:holdings){
            if(h.instrumentId()<1||h.quantity()<=0||h.costPaise()<0||!seen.add(h.instrumentId())){
                blockers.add("INVALID_POSITION");continue;
            }
            var tick=ticks.get(h.instrumentId());
            if(tick==null||tick.ltp()==null||tick.ltp().signum()<=0||tick.exchangeAt()==null
                    ||tick.exchangeAt().isAfter(at)||tick.exchangeAt().isBefore(at.minusSeconds(maxAgeSeconds))){
                blockers.add("MARK_UNAVAILABLE:"+h.instrumentId());continue;
            }
            BigDecimal value=tick.ltp().multiply(BigDecimal.valueOf(h.quantity()));
            positions.add(new Marked(h.instrumentId(),BigDecimal.valueOf(h.costPaise(),2),value));
            gross=gross.add(value);
        }
        return new Report(positions,blockers,blockers.isEmpty()?gross:null);
    }
}
