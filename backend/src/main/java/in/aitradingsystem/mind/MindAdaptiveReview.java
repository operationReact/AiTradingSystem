package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** MM09 research-only diagnostics. Never modifies a strategy, model or permission.
 * Equal-sized time windows and exact evidence identities must be supplied by the reader.
 */
public final class MindAdaptiveReview {
    private MindAdaptiveReview(){}
    public static final int MIN_SAMPLE=30;
    public record Window(long observations,long positive,BigDecimal meanNetBps) {
        public Window{
            if(observations<0||positive<0||positive>observations
                ||(observations==0)!=(meanNetBps==null))
                throw new IllegalArgumentException("Invalid outcome window");
        }
    }
    public record Review(String state,BigDecimal meanChangeBps,List<String> reasons){
        public Review{reasons=List.copyOf(reasons);}
        public boolean promotionAuthorized(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    /** A conservative review trigger, not a statistical significance claim.
     * Baselines must be from the same cohort, evaluator and cost method.
     * No auto-suspension or promotion; no invented score for absent outcomes.
     */
    public static Review compare(Window baseline,Window recent){
        if(baseline==null||recent==null||baseline.observations()<MIN_SAMPLE||recent.observations()<MIN_SAMPLE)
            return new Review("INSUFFICIENT_EVIDENCE",null,List.of("MINIMUM_30_OUTCOMES_PER_WINDOW"));
        BigDecimal delta=recent.meanNetBps().subtract(baseline.meanNetBps());
        if(baseline.meanNetBps().signum()>0&&recent.meanNetBps().signum()<=0)
            return new Review("SUSPENSION_REVIEW_REQUIRED",delta,List.of("POSITIVE_BASELINE_TO_NONPOSITIVE_RECENT"));
        if(recent.meanNetBps().signum()<=0)
            return new Review("ABSTENTION_REVIEW_REQUIRED",delta,List.of("NONPOSITIVE_RECENT_NET_OUTCOME"));
        if(delta.signum()<0)
            return new Review("DETERIORATION_REVIEW",delta,List.of("LOWER_RECENT_NET_MEAN","SIGNIFICANCE_NOT_ESTABLISHED"));
        return new Review("OBSERVE_ONLY",delta,List.of("NO_AUTOMATIC_PROMOTION"));
    }
}
