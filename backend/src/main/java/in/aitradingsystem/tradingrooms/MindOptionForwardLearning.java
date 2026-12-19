package in.aitradingsystem.tradingrooms;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Cost-inclusive forward evidence. Only bounded PAPER candidate priority may adapt; never exit, risk or sizing rules. */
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
    /** Training and later-session validation must agree; no adjustment before both minima. */
    static int priorityAdjustment(Evidence evidence){
        if(evidence==null||evidence.trainingCount()<TRAIN_MIN||evidence.validationCount()<VALIDATION_MIN
            ||evidence.trainingReturn()==null||evidence.validationReturn()==null)return 0;
        double train=evidence.trainingReturn(),validation=evidence.validationReturn();
        if(!Double.isFinite(train)||!Double.isFinite(validation))return 0;
        if(train>=0.005&&validation>=0.005)return (int)Math.max(1,Math.min(10,Math.round(Math.min(train,validation)*100)));
        if(train<=-0.005&&validation<=-0.005)return -(int)Math.max(1,Math.min(10,Math.round(Math.min(-train,-validation)*100)));
        return 0;
    }
    private static Double mean(List<Outcome> rows){
        return rows.isEmpty()?null:rows.stream().mapToDouble(o->(double)o.pnl()/o.locked()).average().orElseThrow();
    }
}
