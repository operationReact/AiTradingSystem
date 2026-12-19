package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.List;

/** Same-expiry basket accounting; positive quantity buys, negative quantity sells. */
final class FnoBasketPayoff {
    private FnoBasketPayoff() {}
    record Leg(String key, String type, BigDecimal strike, int quantity, BigDecimal bid, BigDecimal ask) {}
    record Cash(long flow, long fees) {
        long net() { return Math.subtractExact(flow,fees); }
    }
    static Cash cash(List<Leg> legs, boolean closing) {
        long flow=0, fees=0;
        for (Leg l:legs) {
            int q=closing?-l.quantity():l.quantity();
            BigDecimal price=q>0?l.ask():l.bid();
            long n=paise(price.multiply(BigDecimal.valueOf(Math.abs(q))));
            if(n<=0) throw new IllegalArgumentException("INVALID_OPTION_NOTIONAL");
            flow=Math.addExact(flow,q>0?-n:n);
            fees=Math.addExact(fees,Math.max(1,Math.addExact(n,1999)/2000));
        }
        return new Cash(flow,fees);
    }
    static long maxLoss(List<Leg> legs) {
        validate(legs);
        long calls=legs.stream().filter(l->"CE".equals(l.type())).mapToLong(Leg::quantity).sum();
        if(calls<0) throw new IllegalArgumentException("UNBOUNDED_CALL_RISK");
        Cash entry=cash(legs,false);
        BigDecimal worst=payoff(legs,BigDecimal.ZERO);
        for(Leg l:legs) worst=worst.min(payoff(legs,l.strike()));
        long minExpiry=Math.addExact(entry.net(),paise(worst));
        // Holding risk at expiration plus an estimated closing-fee allowance.
        // Actual close costs are recorded separately, never capped to this estimate.
        return Math.max(1,Math.addExact(Math.max(0,Math.negateExact(minExpiry)),entry.fees()));
    }
    /** Illustrative +20% upside stress, NOT a maximum loss or a guarantee.
     * Bare 1x2 calls retain unlimited tail risk; require fresh broker margin separately. */
    static long callRatioStressReserve(List<Leg> legs,BigDecimal spot){
        validate(legs);
        if(spot==null||spot.signum()<=0||legs.size()!=2||legs.stream().anyMatch(l->!"CE".equals(l.type())))
            throw new IllegalArgumentException("CALL_RATIO_STRESS_INPUT_INVALID");
        var bought=legs.stream().filter(l->l.quantity()>0).findFirst().orElseThrow(()->new IllegalArgumentException("CALL_RATIO_LONG_REQUIRED"));
        var sold=legs.stream().filter(l->l.quantity()<0).findFirst().orElseThrow(()->new IllegalArgumentException("CALL_RATIO_SHORT_REQUIRED"));
        if(sold.quantity()!=-2L*bought.quantity()||sold.strike().compareTo(bought.strike())<=0)
            throw new IllegalArgumentException("CALL_RATIO_STRUCTURE_INVALID");
        BigDecimal worst=payoff(legs,BigDecimal.ZERO).min(payoff(legs,spot.multiply(new BigDecimal("1.20"))));
        for(var leg:legs)worst=worst.min(payoff(legs,leg.strike()));
        var entry=cash(legs,false);
        long minimum=Math.addExact(entry.net(),paise(worst));
        return Math.max(1,Math.addExact(Math.max(0,Math.negateExact(minimum)),entry.fees()));
    }
    /** Cash settlement is not a quote or a market order. Zero intrinsic is valid. */
    record SettlementLeg(String type,BigDecimal strike,int quantity) {}
    static BigDecimal intrinsic(SettlementLeg leg,BigDecimal spot) {
        if(spot==null||spot.signum()<=0||leg.strike()==null||leg.strike().signum()<=0
            ||leg.quantity()==0||Math.abs((long)leg.quantity())>20000
            ||!("CE".equals(leg.type())||"PE".equals(leg.type())))
            throw new IllegalArgumentException("INVALID_SETTLEMENT_INPUT");
        return ("CE".equals(leg.type())?spot.subtract(leg.strike()):leg.strike().subtract(spot)).max(BigDecimal.ZERO);
    }
    static Cash settle(List<SettlementLeg> legs,BigDecimal spot) {
        if(legs==null||legs.isEmpty()||legs.size()>4)throw new IllegalArgumentException("INVALID_BASKET_SIZE");
        long flow=0,fees=0;
        for(var leg:legs){
            long n=paise(intrinsic(leg,spot).multiply(BigDecimal.valueOf(Math.abs(leg.quantity()))));
            flow=Math.addExact(flow,leg.quantity()>0?n:-n);
            // Same virtual fee estimate as quote closes, not a broker/exchange tax calculation.
            if(n>0)fees=Math.addExact(fees,Math.max(1,Math.addExact(n,1999)/2000));
        }
        return new Cash(flow,fees);
    }
    private static BigDecimal payoff(List<Leg> legs,BigDecimal spot) {
        BigDecimal v=BigDecimal.ZERO;
        for(Leg l:legs) {
            BigDecimal intrinsic=("CE".equals(l.type())?spot.subtract(l.strike()):l.strike().subtract(spot)).max(BigDecimal.ZERO);
            v=v.add(intrinsic.multiply(BigDecimal.valueOf(l.quantity())));
        }
        return v;
    }
    /** Capital to hold for a basket that has already realised {@code realisedNetPaise}
     * (entry and adjustment cash after fees): its worst expiry value over the
     * listed strikes plus a closing-fee allowance. Net short calls are unbounded. */
    static long requiredLock(List<Leg> legs,long realisedNetPaise) {
        validate(legs);
        long calls=legs.stream().filter(l->"CE".equals(l.type())).mapToLong(Leg::quantity).sum();
        if(calls<0) throw new IllegalArgumentException("UNBOUNDED_CALL_RISK");
        BigDecimal worst=payoff(legs,BigDecimal.ZERO);
        for(Leg l:legs) worst=worst.min(payoff(legs,l.strike()));
        long closeFees=0;
        for(Leg l:legs){
            BigDecimal price=l.quantity()>0?l.bid():l.ask();
            long n=paise(price.multiply(BigDecimal.valueOf(Math.abs(l.quantity()))));
            closeFees=Math.addExact(closeFees,Math.max(1,Math.addExact(n,1999)/2000));
        }
        long minimum=Math.addExact(realisedNetPaise,paise(worst));
        return Math.max(1,Math.addExact(Math.max(0,Math.negateExact(minimum)),closeFees));
    }
    static void validate(List<Leg> legs) {
        if(legs==null||legs.isEmpty()||legs.size()>4) throw new IllegalArgumentException("INVALID_BASKET_SIZE");
        var keys=new HashSet<String>();
        for(Leg l:legs) {
            if(l==null||l.key()==null||!keys.add(l.key())||!("CE".equals(l.type())||"PE".equals(l.type()))
                ||l.strike()==null||l.strike().signum()<=0||l.quantity()==0||Math.abs((long)l.quantity())>20000
                ||l.bid()==null||l.ask()==null||l.bid().signum()<=0||l.ask().compareTo(l.bid())<0)
                throw new IllegalArgumentException("INVALID_BASKET_LEG");
        }
    }
    static long paise(BigDecimal amount) { return amount.movePointRight(2).setScale(0,RoundingMode.HALF_UP).longValueExact(); }
}
