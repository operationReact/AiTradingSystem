package in.aitradingsystem.tradingrooms;

import java.util.List;

/**
 * Realized-versus-implied volatility helpers. Inputs must be actual observed
 * closes and IV points; too few observations return null rather than a guess.
 * Not yet wired into the basket worker's entry gates.
 */
final class MindOptionVolatility {
    private MindOptionVolatility() {}
    static final int MIN_CLOSES=20;
    static final int MIN_IV_POINTS=10;

    /** Annualized close-to-close volatility in percent (same unit as option IV). */
    static Double realizedVolatilityPercent(List<Double> closes,double periodsPerYear){
        if(closes==null||closes.size()<MIN_CLOSES||!(periodsPerYear>0))return null;
        double[] r=new double[closes.size()-1];
        for(int i=1;i<closes.size();i++){
            Double a=closes.get(i-1),b=closes.get(i);
            if(a==null||b==null||!(a>0)||!(b>0)||!Double.isFinite(a)||!Double.isFinite(b))return null;
            r[i-1]=Math.log(b/a);
        }
        double mean=0;for(double x:r)mean+=x;mean/=r.length;
        double var=0;for(double x:r)var+=(x-mean)*(x-mean);var/=(r.length-1);
        return Math.sqrt(var*periodsPerYear)*100;
    }

    /** IV minus realized volatility in vol points; positive means options price more movement than observed. */
    static Double ivPremium(Double impliedPercent,Double realizedPercent){
        if(impliedPercent==null||realizedPercent==null||!Double.isFinite(impliedPercent)||!Double.isFinite(realizedPercent))return null;
        return impliedPercent-realizedPercent;
    }

    /** Latest IV against the mean of earlier observations; 10% relative change bands. */
    static String ivTrend(List<Double> ivSeries){
        if(ivSeries==null||ivSeries.size()<MIN_IV_POINTS)return "INSUFFICIENT_DATA";
        for(var v:ivSeries)if(v==null||!(v>0)||!Double.isFinite(v))return "INSUFFICIENT_DATA";
        double last=ivSeries.getLast();
        double prior=ivSeries.subList(0,ivSeries.size()-1).stream().mapToDouble(Double::doubleValue).average().orElse(0);
        if(last>=prior*1.10)return "EXPANDING";
        if(last<=prior*0.90)return "CONTRACTING";
        return "STABLE";
    }
}
