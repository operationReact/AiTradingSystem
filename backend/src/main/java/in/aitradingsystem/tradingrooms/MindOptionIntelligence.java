package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.*;
import java.util.*;

/** Experimental, deterministic PAPER research features. No probability estimates or order authority.
 * V3 observations and REST chain reference statistics are deliberately kept separate.
 */
final class MindOptionIntelligence {
    private MindOptionIntelligence() {}
    private static final MathContext MC=MathContext.DECIMAL64;
    private static final BigDecimal TWO=BigDecimal.valueOf(2);
    private static final BigDecimal DELTA_TARGET=new BigDecimal("0.25");
    record Snapshot(Instant evaluatedAt, LocalDate expiry, String status, String source,
                    Instant chainRetrievedAt, int listedSampleStrikes, int completeOiStrikes,
                    BigDecimal atmIv, BigDecimal putCallSkew, BigDecimal atmStraddleMid,
                    BigDecimal sampledPcr, BigDecimal sampledMaxPain, BigDecimal maxCallOiStrike,
                    BigDecimal maxPutOiStrike, Long callOiChange, Long putOiChange,
                    FnoIvRankResearchService.IvContext normalizedIv, boolean liveMoney) {}
    record Exposure(BigDecimal delta,BigDecimal gamma,BigDecimal theta,BigDecimal vega) {}
    record Qualification(String reason,Exposure exposure) {
        boolean eligible(){return "OPTIONS_INTELLIGENCE_QUALIFIED".equals(reason);}
    }
    static Snapshot inspect(CustomerPaperFnoMarketController.Market market, BigDecimal anchor,
                            FnoIvRankResearchService.IvContext context, Instant now){
        // Any listed underlying; the caller passes an IV-rank context only for NIFTY (STR-201 series).
        if(market==null||!market.displayRightsVerified()||market.underlyingKey()==null)
            return new Snapshot(now,null,"BLOCKED","NONE",null,0,0,null,null,null,null,null,null,null,null,null,null,false);
        var rows=market.strikes()==null?List.<CustomerPaperFnoMarketController.Strike>of():market.strikes().stream()
            .filter(r->r!=null&&positive(r.strikePrice())&&r.call()!=null&&r.put()!=null)
            .sorted(Comparator.comparing(CustomerPaperFnoMarketController.Strike::strikePrice)).toList();
        BigDecimal atmIv=null,skew=null,straddle=null;
        if(positive(anchor)&&!rows.isEmpty()){
            var atm=rows.stream().min(Comparator.comparing(r->r.strikePrice().subtract(anchor).abs())).orElseThrow();
            if(fresh(atm.call(),now)&&fresh(atm.put(),now)&&iv(atm.call())&&iv(atm.put())
                &&coherent(atm.call(),atm.put())){
                atmIv=atm.call().iv().add(atm.put().iv(),MC).divide(TWO,MC);
                if(priced(atm.call())&&priced(atm.put()))
                    straddle=mid(atm.call()).add(mid(atm.put()),MC);
            }
            var call=deltaRow(rows,true,anchor,now);
            var put=deltaRow(rows,false,anchor,now);
            if(call!=null&&put!=null&&coherent(call.call(),put.put()))
                skew=put.put().iv().subtract(call.call().iv(),MC);
        }
        BigDecimal pcr=null,pain=null,callStrike=null,putStrike=null;
        Long callChange=null,putChange=null;
        int complete=0;
        var reference=market.chainSnapshotIndicators();
        if(reference!=null&&market.snapshotAt()!=null&&!market.snapshotAt().isAfter(now)
                &&!market.snapshotAt().isBefore(now.minusSeconds(60))){
            var data=new ArrayList<Oi>();
            var seen=new HashSet<BigDecimal>();
            for(var r:rows){
                if(!seen.add(r.strikePrice().stripTrailingZeros()))continue;
                var c=reference.get(r.call().instrumentKey());var p=reference.get(r.put().instrumentKey());
                if(c==null||p==null||!validOi(c.openInterest())||!validOi(p.openInterest()))continue;
                data.add(new Oi(r.strikePrice(),c.openInterest(),p.openInterest(),c.previousOpenInterest(),p.previousOpenInterest()));
            }
            complete=data.size();
            if(complete>=5){
                try {
                    long calls=0,puts=0,dc=0,dp=0,maxCall=-1,maxPut=-1;
                    boolean change=true;
                    for(var row:data){
                        calls=Math.addExact(calls,row.calls());puts=Math.addExact(puts,row.puts());
                        if(row.calls()>maxCall){maxCall=row.calls();callStrike=row.strike();}
                        if(row.puts()>maxPut){maxPut=row.puts();putStrike=row.strike();}
                        if(validOi(row.previousCalls())&&validOi(row.previousPuts())){
                            dc=Math.addExact(dc,row.calls()-row.previousCalls());
                            dp=Math.addExact(dp,row.puts()-row.previousPuts());
                        }else change=false;
                    }
                    if(calls>0)pcr=BigDecimal.valueOf(puts).divide(BigDecimal.valueOf(calls),MC);
                    if(maxCall<=0)callStrike=null;if(maxPut<=0)putStrike=null;
                    if(change){callChange=dc;putChange=dp;}
                    if(calls>0&&puts>0){
                        // Restricted to the observed strikes, never represented as full-chain max pain.
                        BigDecimal lowest=null;
                        for(var target:data){
                            BigDecimal payout=BigDecimal.ZERO;
                            for(var row:data){
                                payout=payout.add(target.strike().subtract(row.strike()).max(BigDecimal.ZERO)
                                    .multiply(BigDecimal.valueOf(row.calls())))
                                    .add(row.strike().subtract(target.strike()).max(BigDecimal.ZERO)
                                    .multiply(BigDecimal.valueOf(row.puts())));
                            }
                            if(lowest==null||payout.compareTo(lowest)<0){lowest=payout;pain=target.strike();}
                        }
                    }
                }catch(ArithmeticException overflow){pcr=null;pain=null;callStrike=null;putStrike=null;callChange=null;putChange=null;}
            }
        }
        var verified=context!=null&&context.asOf()!=null&&!context.asOf().isAfter(now)
                &&!context.asOf().isBefore(now.minusSeconds(180))?context:null;
        return new Snapshot(now,market.expiry(),atmIv!=null?"OBSERVED":"PARTIAL","UPSTOX_V3_AND_V2_REFERENCE",
            market.snapshotAt(),rows.size(),complete,atmIv,skew,straddle,pcr,pain,callStrike,putStrike,callChange,putChange,verified,false);
    }
    private record Oi(BigDecimal strike,long calls,long puts,Long previousCalls,Long previousPuts) {}
    static boolean validOi(Long n){return n!=null&&n>=0;}
    private static boolean positive(BigDecimal n){return n!=null&&n.signum()>0;}
    private static boolean iv(CustomerPaperFnoMarketController.Leg l){
        return l!=null&&positive(l.iv())&&l.iv().compareTo(BigDecimal.valueOf(500))<=0;
    }
    private static boolean delta(CustomerPaperFnoMarketController.Leg l){
        return l!=null&&l.delta()!=null&&l.delta().abs().compareTo(BigDecimal.ONE)<=0
            &&("CE".equals(l.side())&&l.delta().signum()>=0||"PE".equals(l.side())&&l.delta().signum()<=0);
    }
    static boolean fresh(CustomerPaperFnoMarketController.Leg l,Instant now){
        return l!=null&&l.quoteFresh()&&l.exchangeAt()!=null&&l.observedAt()!=null
            &&!l.exchangeAt().isAfter(l.observedAt())&&!l.observedAt().isAfter(now)&&!l.exchangeAt().isBefore(now.minusSeconds(15));
    }
    private static boolean coherent(CustomerPaperFnoMarketController.Leg a,CustomerPaperFnoMarketController.Leg b){
        return Duration.between(a.exchangeAt(),b.exchangeAt()).abs().compareTo(Duration.ofSeconds(5))<=0;
    }
    private static boolean priced(CustomerPaperFnoMarketController.Leg l){
        return positive(l.bid())&&l.ask()!=null&&l.ask().compareTo(l.bid())>=0;
    }
    private static BigDecimal mid(CustomerPaperFnoMarketController.Leg l){return l.bid().add(l.ask(),MC).divide(TWO,MC);}
    static CustomerPaperFnoMarketController.Strike deltaRow(List<CustomerPaperFnoMarketController.Strike> rows,
            boolean call, BigDecimal anchor, Instant now){
        return rows.stream().filter(r->r!=null&&positive(r.strikePrice())
            &&(call?r.strikePrice().compareTo(anchor)>0:r.strikePrice().compareTo(anchor)<0))
            .filter(r->{var l=call?r.call():r.put();return fresh(l,now)&&iv(l)&&delta(l)
                &&l.delta().abs().compareTo(new BigDecimal("0.15"))>=0
                &&l.delta().abs().compareTo(new BigDecimal("0.40"))<=0;})
            .min(Comparator.comparing(r->(call?r.call():r.put()).delta().abs().subtract(DELTA_TARGET).abs())).orElse(null);
    }
    /** Relative strategy priority only, not a return forecast. High IV is not itself a sell signal. */
    static int score(String id,Snapshot s){
        return scoreContext(id,s==null?null:s.normalizedIv());
    }
    static int scoreContext(String id,FnoIvRankResearchService.IvContext context){
        int base=50;
        var rank=context==null?null:context.rank();
        boolean high=rank!=null&&rank.compareTo(BigDecimal.valueOf(70))>=0;
        boolean low=rank!=null&&rank.compareTo(BigDecimal.valueOf(30))<=0;
        switch(id){
            case "strategy.STR-194","strategy.STR-195" -> {return high?55:0;}
            case "strategy.STR-185","strategy.STR-186","strategy.STR-196","strategy.STR-197" -> {base+=high?25:low?-25:0;}
            case "strategy.STR-181","strategy.STR-182","strategy.STR-192","strategy.STR-193","experimental.CALL_BACKSPREAD","experimental.PUT_BACKSPREAD" -> {base+=low?25:high?-25:0;}
            case "strategy.STR-183","strategy.STR-184" -> {base+=high?10:0;}
            case "experimental.CALL_BROKEN_WING_BUTTERFLY","experimental.PUT_BROKEN_WING_BUTTERFLY" -> {base+=high?15:low?-15:0;}
            // Net short premium with large tail exposure: only with verified high IV.
            case "strategy.STR-190","strategy.STR-191" -> {return high?45:0;}
            case "strategy.STR-202" -> {return high?55:0;}
            case "strategy.STR-201" -> {return context!=null&&context.reason()!=null&&(context.reason().equals("IV_RANK_HIGH_IV_PULLBACK_RESEARCH_ONLY")||context.reason().equals("IV_RANK_LOW_IV_REBOUND_RESEARCH_ONLY"))?50:0;}
            default -> {}
        }
        return base;
    }
    static boolean neutral(String id){return Set.of("strategy.STR-202","strategy.STR-201","strategy.STR-192","strategy.STR-193","strategy.STR-194","strategy.STR-195","strategy.STR-196","strategy.STR-197").contains(id);}
    /** Contract-level entry check; no missing Greeks, no phantom top-of-book size.
     * Exits deliberately do not use this filter. Delta is share-equivalent, not rupees.
     */
    static Qualification qualify(String id,List<FnoBasketPlan.Part> parts,Instant now,Snapshot near,Snapshot far){
        return qualifyInternal(id,parts,now,near,far,true);
    }
    static Qualification qualifyResearch(String id,List<FnoBasketPlan.Part> parts,Instant now,Snapshot near,Snapshot far){
        return qualifyInternal(id,parts,now,near,far,false);
    }
    private static Qualification qualifyInternal(String id,List<FnoBasketPlan.Part> parts,Instant now,Snapshot near,Snapshot far,boolean executionEligibility){
        if(parts==null||parts.isEmpty())return new Qualification("OPTIONS_STRIKES_UNAVAILABLE",null);
        if(score(id,near)==0)return new Qualification("OPTIONS_SHORT_IV_CONTEXT_REQUIRED",null);
        if(MindOptionIvRankExecution.ID.equals(id)&&!MindOptionIvRankExecution.matches(
                MindOptionIvRankExecution.regime(near==null?null:near.normalizedIv(),now),parts))
            return new Qualification("OPTIONS_IV_REVERSAL_NOT_VERIFIED",null);
        if(MindOptionStrategyResearch.crossExpiry(id)){
            if(near==null||far==null||near.atmIv()==null||far.atmIv()==null)
                return new Qualification("OPTIONS_TERM_STRUCTURE_UNAVAILABLE",null);
            if("strategy.STR-199".equals(id)&&near.atmIv().compareTo(far.atmIv())<0)
                return new Qualification("OPTIONS_CALENDAR_NEAR_IV_BELOW_FAR",null);
        }
        BigDecimal d=BigDecimal.ZERO,g=d,t=d,v=d;
        int lot=parts.getFirst().leg()==null?0:parts.getFirst().leg().lotSize();
        if(lot<=0)return new Qualification("OPTIONS_LOT_UNAVAILABLE",null);
        for(var p:parts){
            var l=p.leg();
            if(!fresh(l,now)||(executionEligibility&&!l.paperEligible())||!priced(l)||!FnoPaperOptionEntrySpread.acceptable(l.bid(),l.ask()))
                return new Qualification("OPTIONS_LEG_LIQUIDITY_UNAVAILABLE",null);
            if(l.lotSize()!=lot||p.lots()==0)return new Qualification("OPTIONS_LOT_MISMATCH",null);
            long units=(long)p.lots()*lot;
            Long depth=p.lots()>0?l.askQuantity():l.bidQuantity();
            if(depth==null||depth<Math.abs(units))return new Qualification("OPTIONS_INSUFFICIENT_QUOTE_DEPTH",null);
            if(!iv(l)||!delta(l)||l.gamma()==null||l.gamma().signum()<0||l.theta()==null||l.vega()==null||l.vega().signum()<0)
                return new Qualification("OPTIONS_LEG_GREEKS_UNAVAILABLE",null);
            var q=BigDecimal.valueOf(units);
            d=d.add(l.delta().multiply(q,MC));g=g.add(l.gamma().multiply(q,MC));
            t=t.add(l.theta().multiply(q,MC));v=v.add(l.vega().multiply(q,MC));
        }
        var exposure=new Exposure(d,g,t,v);
        if(MindOptionEventForward.ID.equals(id)&&(v.signum()>=0||t.signum()<=0))
            return new Qualification("VOL_CRUSH_NEGATIVE_VEGA_POSITIVE_THETA_REQUIRED",exposure);
        if(neutral(id)
                &&d.abs().compareTo(BigDecimal.valueOf(lot).multiply(new BigDecimal("0.35")))>0)
            return new Qualification("OPTIONS_NEUTRAL_DELTA_LIMIT",exposure);
        return new Qualification("OPTIONS_INTELLIGENCE_QUALIFIED",exposure);
    }
}
