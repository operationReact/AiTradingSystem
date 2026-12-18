package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.provider.upstox.UpstoxAnalyticsSource;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.*;

/**
 * Options market analytics from actual provider observations. Separate from
 * the sampled near-ATM statistics in {@link MindOptionIntelligence}: full-chain
 * values are computed over every strike of the provider's V2 chain snapshot
 * and labelled as such. Missing inputs give nulls, never zeros.
 */
final class MindOptionMarketAnalytics {
    private MindOptionMarketAnalytics() {}
    private static final MathContext MC=MathContext.DECIMAL64;

    record FullChain(int strikes,int strikesWithOi,long callOi,long putOi,BigDecimal pcr,BigDecimal maxPain,
                     Long callOiChange,Long putOiChange,BigDecimal maxCallOiStrike,BigDecimal maxPutOiStrike,String status) {}

    /** Every listed strike in the snapshot. COMPLETE needs OI on both sides of at least 95% of strikes. */
    static FullChain fullChain(UpstoxAnalyticsSource.OptionChainSnapshot chain){
        if(chain==null||chain.strikes()==null||chain.strikes().isEmpty())
            return new FullChain(0,0,0,0,null,null,null,null,null,null,"UNAVAILABLE");
        record Row(BigDecimal strike,long call,long put,long prevCall,long prevPut){}
        var rows=new ArrayList<Row>();
        var seen=new HashSet<BigDecimal>();
        int total=0;
        for(var s:chain.strikes()){
            if(s==null||s.strikePrice()==null||s.strikePrice().signum()<=0||!seen.add(s.strikePrice().stripTrailingZeros()))continue;
            total++;
            if(s.call()==null||s.put()==null||s.call().openInterest()<0||s.put().openInterest()<0)continue;
            rows.add(new Row(s.strikePrice(),s.call().openInterest(),s.put().openInterest(),
                s.call().previousOpenInterest(),s.put().previousOpenInterest()));
        }
        if(rows.isEmpty())return new FullChain(total,0,0,0,null,null,null,null,null,null,"UNAVAILABLE");
        try{
            long calls=0,puts=0,dc=0,dp=0,maxC=-1,maxP=-1;boolean change=true;
            BigDecimal cStrike=null,pStrike=null;
            for(var r:rows){
                calls=Math.addExact(calls,r.call());puts=Math.addExact(puts,r.put());
                if(r.call()>maxC){maxC=r.call();cStrike=r.strike();}
                if(r.put()>maxP){maxP=r.put();pStrike=r.strike();}
                if(r.prevCall()>=0&&r.prevPut()>=0){dc=Math.addExact(dc,r.call()-r.prevCall());dp=Math.addExact(dp,r.put()-r.prevPut());}
                else change=false;
            }
            BigDecimal pcr=calls>0?BigDecimal.valueOf(puts).divide(BigDecimal.valueOf(calls),MC):null;
            BigDecimal pain=null,lowest=null;
            if(calls>0&&puts>0)for(var target:rows){
                BigDecimal payout=BigDecimal.ZERO;
                for(var r:rows)payout=payout.add(target.strike().subtract(r.strike()).max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(r.call())))
                    .add(r.strike().subtract(target.strike()).max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(r.put())));
                if(lowest==null||payout.compareTo(lowest)<0){lowest=payout;pain=target.strike();}
            }
            String status=rows.size()*100L>=total*95L?"FULL_CHAIN_COMPLETE":"FULL_CHAIN_PARTIAL_OI";
            return new FullChain(total,rows.size(),calls,puts,pcr,pain,change?dc:null,change?dp:null,
                maxC>0?cStrike:null,maxP>0?pStrike:null,status);
        }catch(ArithmeticException overflow){
            return new FullChain(total,rows.size(),0,0,null,null,null,null,null,null,"OVERFLOW");
        }
    }

    record SurfacePoint(BigDecimal strike,BigDecimal moneyness,BigDecimal callIv,BigDecimal putIv) {}
    record ExpirySlice(LocalDate expiry,long daysToExpiry,BigDecimal spot,BigDecimal atmIv,BigDecimal skew25,
                       List<SurfacePoint> points) {}

    /** IV by strike for one expiry; skew is 25-delta put IV minus 25-delta call IV from provider Greeks. */
    static ExpirySlice slice(UpstoxAnalyticsSource.OptionChainSnapshot chain,LocalDate today){
        if(chain==null||chain.strikes()==null||chain.strikes().isEmpty()||today==null)return null;
        var first=chain.strikes().getFirst();
        var spot=first.underlyingSpotPrice();
        if(spot==null||spot.signum()<=0||first.expiry()==null)return null;
        var points=new ArrayList<SurfacePoint>();
        UpstoxAnalyticsSource.FnoOptionStrike atm=null;
        BigDecimal callIv25=null,putIv25=null,bestC=null,bestP=null;
        var quarter=new BigDecimal("0.25");
        for(var s:chain.strikes()){
            if(s==null||s.strikePrice()==null||s.strikePrice().signum()<=0||s.call()==null||s.put()==null)continue;
            var c=iv(s.call().iv()); var p=iv(s.put().iv());
            if(c==null&&p==null)continue;
            var m=s.strikePrice().divide(spot,MC).subtract(BigDecimal.ONE);
            // Keep the slice bounded to +/-15% moneyness: a readable surface, not a calibration.
            if(m.abs().compareTo(new BigDecimal("0.15"))>0)continue;
            points.add(new SurfacePoint(s.strikePrice(),m,c,p));
            if(c!=null&&p!=null&&(atm==null||s.strikePrice().subtract(spot).abs().compareTo(atm.strikePrice().subtract(spot).abs())<0))atm=s;
            var cd=s.call().delta(); var pd=s.put().delta();
            if(c!=null&&cd!=null&&cd.signum()>0&&cd.compareTo(BigDecimal.ONE)<=0){
                var d=cd.subtract(quarter).abs(); if(bestC==null||d.compareTo(bestC)<0){bestC=d;callIv25=c;}}
            if(p!=null&&pd!=null&&pd.signum()<0&&pd.compareTo(BigDecimal.ONE.negate())>=0){
                var d=pd.abs().subtract(quarter).abs(); if(bestP==null||d.compareTo(bestP)<0){bestP=d;putIv25=p;}}
        }
        points.sort(Comparator.comparing(SurfacePoint::strike));
        BigDecimal atmIv=atm==null?null:iv(atm.call().iv()).add(iv(atm.put().iv())).divide(BigDecimal.valueOf(2),MC);
        // Only accept a skew when both legs are genuinely near 25 delta.
        var tolerance=new BigDecimal("0.10");
        BigDecimal skew=callIv25!=null&&putIv25!=null&&bestC.compareTo(tolerance)<=0&&bestP.compareTo(tolerance)<=0?putIv25.subtract(callIv25):null;
        return new ExpirySlice(first.expiry(),java.time.temporal.ChronoUnit.DAYS.between(today,first.expiry()),spot,atmIv,skew,List.copyOf(points));
    }
    private static BigDecimal iv(BigDecimal v){return v!=null&&v.signum()>0&&v.compareTo(BigDecimal.valueOf(500))<=0?v:null;}

    /** Near-minus-far ATM IV of the first two slices: positive = inverted (event or expiry stress). */
    static String termStructure(List<ExpirySlice> slices){
        var usable=slices==null?List.<ExpirySlice>of():slices.stream().filter(s->s!=null&&s.atmIv()!=null).toList();
        if(usable.size()<2)return "INSUFFICIENT_EXPIRIES";
        var diff=usable.get(0).atmIv().subtract(usable.get(1).atmIv());
        if(diff.compareTo(BigDecimal.ONE)>0)return "INVERTED";
        if(diff.compareTo(BigDecimal.ONE.negate())<0)return "CONTANGO";
        return "FLAT";
    }

    record ExpiryDay(LocalDate expiry,long daysToExpiry,boolean expiryDay,BigDecimal straddle,BigDecimal impliedMovePercent,
                     BigDecimal expectedLow,BigDecimal expectedHigh) {}
    /** Expiry context from the observed ATM straddle; the implied move is the market price, not a forecast. */
    static ExpiryDay expiryDay(LocalDate expiry,LocalDate today,BigDecimal spot,BigDecimal straddle){
        if(expiry==null||today==null)return null;
        long dte=java.time.temporal.ChronoUnit.DAYS.between(today,expiry);
        BigDecimal move=null,low=null,high=null;
        if(spot!=null&&spot.signum()>0&&straddle!=null&&straddle.signum()>0){
            move=straddle.divide(spot,MC).multiply(BigDecimal.valueOf(100));
            low=spot.subtract(straddle);high=spot.add(straddle);
        }
        return new ExpiryDay(expiry,dte,dte==0,straddle,move,low,high);
    }

    record Liquidity(int legs,int paperEligible,BigDecimal medianSpreadBps,Long medianTopDepth,String status) {}
    /** Execution quality of the 24 near-ATM legs the PAPER worker would trade. */
    static Liquidity liquidity(List<CustomerPaperFnoMarketController.Strike> rows){
        if(rows==null||rows.isEmpty())return new Liquidity(0,0,null,null,"UNAVAILABLE");
        var spreads=new ArrayList<BigDecimal>();var depths=new ArrayList<Long>();
        int legs=0,eligible=0;
        for(var r:rows){
            if(r==null)continue;
            for(var l:new CustomerPaperFnoMarketController.Leg[]{r.call(),r.put()}){
                if(l==null)continue;
                legs++;
                if(l.paperEligible())eligible++;
                if(l.bid()!=null&&l.ask()!=null&&l.bid().signum()>0&&l.ask().compareTo(l.bid())>=0){
                    var mid=l.bid().add(l.ask()).divide(BigDecimal.valueOf(2),MC);
                    spreads.add(l.ask().subtract(l.bid()).divide(mid,MC).multiply(BigDecimal.valueOf(10000)));
                }
                if(l.bidQuantity()!=null&&l.askQuantity()!=null)depths.add(Math.min(l.bidQuantity(),l.askQuantity()));
            }
        }
        Collections.sort(spreads);Collections.sort(depths);
        var spread=spreads.isEmpty()?null:spreads.get(spreads.size()/2);
        var depth=depths.isEmpty()?null:depths.get(depths.size()/2);
        String status=spread==null?"NO_TWO_SIDED_QUOTES":spread.compareTo(BigDecimal.valueOf(200))<=0?"TIGHT":spread.compareTo(BigDecimal.valueOf(500))<=0?"ACCEPTABLE":"WIDE";
        return new Liquidity(legs,eligible,spread,depth,status);
    }

    record Volatility(Double realized20dPercent,BigDecimal atmIvPercent,Double ivPremium,String ivVersusRealized,String ivTrend,int ivObservations) {}
    /** IV against 20-session close-to-close realized volatility, plus the in-process IV trend. */
    static Volatility volatility(List<Double> dailyCloses,BigDecimal atmIv,List<Double> ivHistory){
        Double hv=null;
        if(dailyCloses!=null&&dailyCloses.size()>=MindOptionVolatility.MIN_CLOSES+1)
            hv=MindOptionVolatility.realizedVolatilityPercent(dailyCloses.subList(dailyCloses.size()-21,dailyCloses.size()),252);
        Double premium=MindOptionVolatility.ivPremium(atmIv==null?null:atmIv.doubleValue(),hv);
        String state="UNAVAILABLE";
        if(premium!=null&&hv!=null&&hv>0){
            double ratio=atmIv.doubleValue()/hv;
            state=ratio>=1.2?"IV_RICH":ratio<=0.8?"IV_CHEAP":"IV_NEAR_REALIZED";
        }
        var history=ivHistory==null?List.<Double>of():ivHistory;
        return new Volatility(hv,atmIv,premium,state,MindOptionVolatility.ivTrend(history),history.size());
    }
}
