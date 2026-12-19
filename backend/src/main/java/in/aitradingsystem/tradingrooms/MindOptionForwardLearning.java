package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Read-only, cost-inclusive forward evidence, never a strategy or sizing mutation. */
final class MindOptionForwardLearning {
    static final int TRAIN_MIN=30, VALIDATION_MIN=15;
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    record Outcome(String strategy,String regime,String profile,long pnl,long locked,Instant closed){}
    public record Evidence(String strategyId,String regime,String exitProfile,int trainingCount,int validationCount,
        int excludedSameDay,Double trainingReturn,Double validationReturn,String status){}
    private record Key(String strategy,String regime,String profile){}
    static List<Evidence> summarize(List<Outcome> outcomes){
        var groups=new LinkedHashMap<Key,List<Outcome>>();
        for(var o:outcomes){
            if(o.locked()<=0||o.closed()==null||o.profile()==null||o.regime()==null)continue;
            groups.computeIfAbsent(new Key(o.strategy(),o.regime(),o.profile()),k->new ArrayList<>()).add(o);
        }
        var result=new ArrayList<Evidence>();
        groups.forEach((key,rows)->{
            rows.sort(Comparator.comparing(Outcome::closed));
            int n=Math.min(TRAIN_MIN,rows.size());
            var train=rows.subList(0,n);
            LocalDate boundary=train.getLast().closed().atZone(IST).toLocalDate();
            var validation=rows.subList(n,rows.size()).stream()
                .filter(o->o.closed().atZone(IST).toLocalDate().isAfter(boundary)).toList();
            var status=n<TRAIN_MIN||validation.size()<VALIDATION_MIN?"INSUFFICIENT_FORWARD_EVIDENCE":"REVIEW_ONLY";
            result.add(new Evidence(key.strategy(),key.regime(),key.profile(),n,validation.size(),
                rows.size()-n-validation.size(),mean(train),mean(validation),status));
        });
        return List.copyOf(result);
    }
    private static Double mean(List<Outcome> rows){
        return rows.isEmpty()?null:rows.stream().mapToDouble(o->(double)o.pnl()/o.locked()).average().orElseThrow();
    }
}
