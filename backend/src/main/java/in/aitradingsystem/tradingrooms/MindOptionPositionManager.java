package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.*;

/**
 * Deterministic PAPER adjustment decisions for one open basket, using only
 * fresh, coherent chain observations (quotes and Greeks) of the basket's own
 * listed expiry. Option legs only: no futures or underlying hedge is invented.
 *
 * <ul>
 *   <li>Short premium (straddle/strangle): a short leg at or beyond 0.50 delta
 *       is rolled to the listed same-type strike nearest 0.25 delta.</li>
 *   <li>Short premium: net delta between 0.35 and 0.65 lots is hedged by buying
 *       one lot of the opposite-delta option that best re-centres it. Above
 *       0.65 lots the existing drift exit applies instead.</li>
 *   <li>Long premium (straddle/strangle) gamma scalp: with net delta beyond 0.35
 *       lots and the winning leg bid above its entry, sell that leg and buy the
 *       same type nearest 0.50 delta.</li>
 * </ul>
 * Every adjustment must reduce absolute net delta, keep at most four open legs,
 * and is limited to three per basket. Risk and cash are re-checked by the caller.
 */
final class MindOptionPositionManager {
    private MindOptionPositionManager() {}
    private static final MathContext MC=MathContext.DECIMAL64;
    static final int MAX_ADJUSTMENTS=3;
    static final BigDecimal HEDGE_TRIGGER=new BigDecimal("0.35");
    static final BigDecimal EXIT_TRIGGER=new BigDecimal("0.65");
    static final BigDecimal ROLL_TRIGGER=new BigDecimal("0.50");

    record Held(String key,String type,BigDecimal strike,int quantity,BigDecimal entryPrice) {}
    /** Positive quantity buys, negative sells; price is the executable side. */
    record Trade(String key,String type,BigDecimal strike,int quantity,BigDecimal price,boolean closesHeld,
                 CustomerPaperFnoMarketController.Leg observation) {}
    record Decision(String kind,String reason,List<Trade> trades,BigDecimal deltaBefore,BigDecimal deltaAfter) {
        boolean actionable(){return !trades.isEmpty();}
    }

    static boolean shortPremium(String id){return Set.of("strategy.STR-194","strategy.STR-195").contains(id);}
    static boolean longPremium(String id){return Set.of("strategy.STR-192","strategy.STR-193").contains(id);}
    /** Iron condor / iron butterfly: defined-risk four-leg structures adjusted by rolling the tested vertical. */
    static boolean fourLeg(String id){return Set.of("strategy.STR-196","strategy.STR-197").contains(id);}

    static Decision decide(String strategy,List<Held> held,List<CustomerPaperFnoMarketController.Strike> chain,
                           int adjustmentsSoFar,Set<String> previouslyHeld,Instant now){
        if(!shortPremium(strategy)&&!longPremium(strategy)&&!fourLeg(strategy))return none("ADJUSTMENT_NOT_DEFINED_FOR_STRATEGY",null);
        if(adjustmentsSoFar>=MAX_ADJUSTMENTS)return none("ADJUSTMENT_LIMIT_REACHED",null);
        if(held==null||held.isEmpty()||chain==null)return none("ADJUSTMENT_INPUT_UNAVAILABLE",null);
        Map<String,CustomerPaperFnoMarketController.Leg> byKey=new HashMap<>();
        for(var row:chain){
            if(row==null||row.strikePrice()==null)continue;
            if(row.call()!=null)byKey.put(row.call().instrumentKey(),row.call());
            if(row.put()!=null)byKey.put(row.put().instrumentKey(),row.put());
        }
        int lot=0;
        BigDecimal delta=BigDecimal.ZERO;
        Instant earliest=null,latest=null;
        for(var h:held){
            var l=byKey.get(h.key());
            if(!usable(l,h.type(),now))return none("ADJUSTMENT_GREEKS_OR_QUOTES_UNAVAILABLE",null);
            if(lot==0)lot=l.lotSize();
            if(l.lotSize()!=lot||lot<=0||h.quantity()%lot!=0)return none("ADJUSTMENT_LOT_MISMATCH",null);
            delta=delta.add(l.delta().multiply(BigDecimal.valueOf(h.quantity()),MC));
            earliest=earliest==null||l.exchangeAt().isBefore(earliest)?l.exchangeAt():earliest;
            latest=latest==null||l.exchangeAt().isAfter(latest)?l.exchangeAt():latest;
        }
        if(java.time.Duration.between(earliest,latest).getSeconds()>5)return none("ADJUSTMENT_QUOTES_INCOHERENT",delta);
        var lotSize=BigDecimal.valueOf(lot);
        var abs=delta.abs();
        // A contract once held by this basket is never reopened (one ledger row per contract).
        Set<String> heldKeys=new HashSet<>(previouslyHeld==null?Set.of():previouslyHeld);held.forEach(h->heldKeys.add(h.key()));

        if(fourLeg(strategy)){
            // Roll the tested vertical (short leg at or beyond 0.50 delta and its same-type wing)
            // to a new short nearest 0.25 delta with the next listed strike further out as the wing.
            for(var h:held){
                var l=byKey.get(h.key());
                if(h.quantity()>=0||l.delta().abs().compareTo(ROLL_TRIGGER)<0)continue;
                boolean call="CE".equals(h.type());
                var wing=held.stream().filter(w->w.quantity()>0&&w.type().equals(h.type())
                    &&(call?w.strike().compareTo(h.strike())>0:w.strike().compareTo(h.strike())<0)).findFirst().orElse(null);
                if(wing==null)return none("FOUR_LEG_WING_UNAVAILABLE",delta);
                var wingLeg=byKey.get(wing.key());
                var target=nearest(chain,h.type(),new BigDecimal("0.25"),new BigDecimal("0.15"),new BigDecimal("0.40"),heldKeys,now,lot);
                if(target==null)return none("ROLL_TARGET_UNAVAILABLE",delta);
                var newWing=nextOut(chain,h.type(),target.strike(),heldKeys,now,lot);
                if(newWing==null)return none("FOUR_LEG_NEW_WING_UNAVAILABLE",delta);
                if(call?target.strike().compareTo(h.strike())<=0:target.strike().compareTo(h.strike())>=0)return none("ROLL_TARGET_NOT_FURTHER_OUT",delta);
                var after=delta.subtract(l.delta().multiply(BigDecimal.valueOf(h.quantity()),MC))
                    .subtract(wingLeg.delta().multiply(BigDecimal.valueOf(wing.quantity()),MC))
                    .add(target.leg().delta().multiply(BigDecimal.valueOf(h.quantity()),MC))
                    .add(newWing.leg().delta().multiply(BigDecimal.valueOf(wing.quantity()),MC));
                // A condor can be near delta-neutral while one side is tested: the roll must cut the
                // tested short's delta and must not leave net delta beyond the neutral tolerance.
                var tolerance=abs.max(lotSize.multiply(HEDGE_TRIGGER));
                if(after.abs().compareTo(tolerance)>0)return none("ROLL_LEAVES_NET_DELTA_OUTSIDE_TOLERANCE",delta);
                return new Decision("ROLL_SHORT_STRIKE","TESTED_VERTICAL_ROLLED_OUT",List.of(
                    new Trade(h.key(),h.type(),h.strike(),-h.quantity(),l.ask(),true,l),
                    new Trade(wing.key(),wing.type(),wing.strike(),-wing.quantity(),wingLeg.bid(),true,wingLeg),
                    new Trade(target.leg().instrumentKey(),h.type(),target.strike(),h.quantity(),target.leg().bid(),false,target.leg()),
                    new Trade(newWing.leg().instrumentKey(),h.type(),newWing.strike(),wing.quantity(),newWing.leg().ask(),false,newWing.leg())),delta,after);
            }
            return none("NO_TESTED_SHORT_LEG",delta);
        }

        if(shortPremium(strategy)){
            // Individual-leg risk first: a short leg that has gone in the money-ish.
            for(var h:held){
                var l=byKey.get(h.key());
                if(h.quantity()<0&&l.delta().abs().compareTo(ROLL_TRIGGER)>=0){
                    var target=nearest(chain,h.type(),new BigDecimal("0.25"),new BigDecimal("0.15"),new BigDecimal("0.40"),heldKeys,now,lot);
                    if(target==null)return none("ROLL_TARGET_UNAVAILABLE",delta);
                    var close=new Trade(h.key(),h.type(),h.strike(),-h.quantity(),l.ask(),true,l);
                    var open=new Trade(target.leg().instrumentKey(),h.type(),target.strike(),h.quantity(),target.leg().bid(),false,target.leg());
                    var after=delta.subtract(l.delta().multiply(BigDecimal.valueOf(h.quantity()),MC))
                        .add(target.leg().delta().multiply(BigDecimal.valueOf(h.quantity()),MC));
                    if(after.abs().compareTo(abs)>=0)return none("ROLL_DOES_NOT_REDUCE_DELTA",delta);
                    return new Decision("ROLL_SHORT_STRIKE","SHORT_LEG_DELTA_AT_OR_ABOVE_0_50",List.of(close,open),delta,after);
                }
            }
            if(abs.compareTo(lotSize.multiply(HEDGE_TRIGGER))<=0)return none("NET_DELTA_WITHIN_TOLERANCE",delta);
            if(abs.compareTo(lotSize.multiply(EXIT_TRIGGER))>0)return none("NET_DELTA_EXIT_ZONE",delta);
            if(held.size()>=4)return none("ADJUSTMENT_LEG_LIMIT",delta);
            String type=delta.signum()>0?"PE":"CE";
            // Desired hedge delta per unit that would bring net delta to zero with one lot.
            var desired=delta.negate().divide(lotSize,MC).abs().min(new BigDecimal("0.60")).max(new BigDecimal("0.20"));
            var target=nearest(chain,type,desired,new BigDecimal("0.20"),new BigDecimal("0.60"),heldKeys,now,lot);
            if(target==null)return none("HEDGE_STRIKE_UNAVAILABLE",delta);
            var after=delta.add(target.leg().delta().multiply(lotSize,MC));
            if(after.abs().compareTo(abs)>=0)return none("HEDGE_DOES_NOT_REDUCE_DELTA",delta);
            return new Decision("DELTA_HEDGE","NET_DELTA_ABOVE_0_35_LOTS",
                List.of(new Trade(target.leg().instrumentKey(),type,target.strike(),lot,target.leg().ask(),false,target.leg())),delta,after);
        }

        // Long premium: rebalance by realising the winning leg (gamma scalp).
        if(abs.compareTo(lotSize.multiply(HEDGE_TRIGGER))<=0)return none("NET_DELTA_WITHIN_TOLERANCE",delta);
        String winning=delta.signum()>0?"CE":"PE";
        for(var h:held){
            if(h.quantity()<=0||!winning.equals(h.type()))continue;
            var l=byKey.get(h.key());
            if(h.entryPrice()==null||l.bid().compareTo(h.entryPrice())<=0)return none("SCALP_LEG_NOT_IN_PROFIT",delta);
            var target=nearest(chain,winning,new BigDecimal("0.50"),new BigDecimal("0.35"),new BigDecimal("0.65"),heldKeys,now,lot);
            if(target==null)return none("SCALP_TARGET_UNAVAILABLE",delta);
            var after=delta.subtract(l.delta().multiply(BigDecimal.valueOf(h.quantity()),MC))
                .add(target.leg().delta().multiply(BigDecimal.valueOf(h.quantity()),MC));
            if(after.abs().compareTo(abs)>=0)return none("SCALP_DOES_NOT_REDUCE_DELTA",delta);
            return new Decision("GAMMA_SCALP","WINNING_LEG_REBALANCED_TO_ATM",List.of(
                new Trade(h.key(),h.type(),h.strike(),-h.quantity(),l.bid(),true,l),
                new Trade(target.leg().instrumentKey(),winning,target.strike(),h.quantity(),target.leg().ask(),false,target.leg())),delta,after);
        }
        return none("SCALP_LEG_UNAVAILABLE",delta);
    }

    /** Portfolio-level entry gate: refuse an entry that pushes room net delta further beyond the limit. */
    static boolean portfolioAllows(BigDecimal roomDelta,BigDecimal candidateDelta,BigDecimal limitShares){
        if(candidateDelta==null)return true;
        if(roomDelta==null||limitShares==null||limitShares.signum()<=0)return false;
        var after=roomDelta.add(candidateDelta);
        return after.abs().compareTo(limitShares)<=0||after.abs().compareTo(roomDelta.abs())<0;
    }

    private record Candidate(BigDecimal strike,CustomerPaperFnoMarketController.Leg leg) {}
    private static Candidate nearest(List<CustomerPaperFnoMarketController.Strike> chain,String type,BigDecimal target,
                                     BigDecimal min,BigDecimal max,Set<String> exclude,Instant now,int lot){
        Candidate best=null;
        for(var row:chain){
            if(row==null||row.strikePrice()==null||row.strikePrice().signum()<=0)continue;
            var l="CE".equals(type)?row.call():row.put();
            if(!usable(l,type,now)||exclude.contains(l.instrumentKey())||l.lotSize()!=lot||!l.paperEligible())continue;
            var d=l.delta().abs();
            if(d.compareTo(min)<0||d.compareTo(max)>0)continue;
            if(!FnoPaperOptionEntrySpread.acceptable(l.bid(),l.ask()))continue;
            if(best==null||d.subtract(target).abs().compareTo(best.leg().delta().abs().subtract(target).abs())<0)
                best=new Candidate(row.strikePrice(),l);
        }
        return best;
    }
    /** The next listed usable strike beyond {@code from} on the OTM side (higher for calls, lower for puts). */
    private static Candidate nextOut(List<CustomerPaperFnoMarketController.Strike> chain,String type,BigDecimal from,
                                     Set<String> exclude,Instant now,int lot){
        boolean call="CE".equals(type);
        Candidate best=null;
        for(var row:chain){
            if(row==null||row.strikePrice()==null)continue;
            if(call?row.strikePrice().compareTo(from)<=0:row.strikePrice().compareTo(from)>=0)continue;
            var l=call?row.call():row.put();
            if(!usable(l,type,now)||exclude.contains(l.instrumentKey())||l.lotSize()!=lot||!l.paperEligible()
                ||!FnoPaperOptionEntrySpread.acceptable(l.bid(),l.ask()))continue;
            if(best==null||row.strikePrice().subtract(from).abs().compareTo(best.strike().subtract(from).abs())<0)best=new Candidate(row.strikePrice(),l);
        }
        return best;
    }
    private static boolean usable(CustomerPaperFnoMarketController.Leg l,String type,Instant now){
        return l!=null&&type.equals(l.side())&&MindOptionIntelligence.fresh(l,now)&&l.delta()!=null
            &&l.delta().abs().compareTo(BigDecimal.ONE)<=0
            &&("CE".equals(type)?l.delta().signum()>=0:l.delta().signum()<=0)
            &&l.bid()!=null&&l.bid().signum()>0&&l.ask()!=null&&l.ask().compareTo(l.bid())>=0;
    }
    private static Decision none(String reason,BigDecimal delta){return new Decision("NONE",reason,List.of(),delta,delta);}
}
