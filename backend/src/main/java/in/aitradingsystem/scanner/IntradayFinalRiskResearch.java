package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayFinalEntryResearch.Direction;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearch.*;

/**
 * Nine typed analytics/risk rules in the final intraday research batch.
 * These are pure observations, not production risk approvals, orders or execution instructions.
 * Parameters are provisional. Trusted snapshots and complete portfolio data are upstream contracts.
 */
public final class IntradayFinalRiskResearch {
    public enum Rule {
        VOLATILITY_TARGETING("STR-082"), RANGE_FORECAST("STR-083"), TIME_EXIT("STR-223"),
        CORRELATION_GATE("STR-225"), VOLATILITY_SIZING("STR-226"), GAP_FILTER("STR-228"),
        LIQUIDITY_CHECK("STR-229"), PARTICIPATION_LIMIT("STR-230"), SLICING_RESEARCH("STR-231");
        private final String id;
        Rule(String id){this.id=id;}
        public String strategyId(){return id;}
    }
    private static final BigDecimal MAX_PARTICIPATION=new BigDecimal("0.10");
    public record VolatilityTarget(Rule rule,double realizedFiveMinuteVolatility,double targetFiveMinuteVolatility,double exposureFraction) {}
    public record RangeForecast(Rule rule,Instant asOf,BigDecimal expectedNextBarTrueRange,BigDecimal observedSessionRange) {}
    public record ExitReading(Rule rule,boolean exitDue,Instant deadline) {}
    public record CorrelationReading(Rule rule,boolean withinLimit,double maxAlignedCorrelation,int positions) {}
    public record Holding(ScanContext context,Direction direction) {}
    public record SizingReading(Rule rule,long hypotheticalQuantity,BigDecimal riskPerShare,BigDecimal notional) {}
    public record GapReading(Rule rule,boolean withinLimit,BigDecimal absoluteGapFraction) {}
    public record Quote(long instrumentId,String tradingSymbol,String exchange,Instant asOf,
            BigDecimal bid,BigDecimal ask,long bidSize,long askSize) {}
    public record LiquidityReading(Rule rule,boolean withinLimit,BigDecimal spreadFraction,BigDecimal meanBarNotional) {}
    public record ParticipationReading(Rule rule,long capPerBar,long remainingQuantity) {}
    public record SliceReading(Rule rule,List<Long> hypotheticalSlices,long totalQuantity) {
        public SliceReading{hypotheticalSlices=List.copyOf(hypotheticalSlices);}
    }

    /** STR-082: same-horizon target divided by 20-return sample volatility, capped at unlevered 100%. */
    public Optional<VolatilityTarget> volatilityTarget(ScanContext context,double target){
        var b=validated(context,21);
        if(b.isEmpty()||!Double.isFinite(target)||target<=0||target>0.10)return Optional.empty();
        double vol=sampleVol(returns(b,20));
        if(!Double.isFinite(vol)||vol<=0)return Optional.empty();
        return Optional.of(new VolatilityTarget(Rule.VOLATILITY_TARGETING,vol,target,Math.min(1,target/vol)));
    }
    /** STR-083: naive next-five-minute true-range forecast; no prediction of price direction or confidence. */
    public Optional<RangeForecast> rangeForecast(ScanContext context){
        var b=validated(context,21);if(b.isEmpty())return Optional.empty();
        BigDecimal sum=BigDecimal.ZERO;
        for(int i=b.size()-20;i<b.size();i++){
            var x=b.get(i);BigDecimal p=b.get(i-1).close();
            sum=sum.add(x.high().subtract(x.low()).max(x.high().subtract(p).abs()).max(x.low().subtract(p).abs()));
        }
        if(sum.signum()<=0)return Optional.empty();
        return Optional.of(new RangeForecast(Rule.RANGE_FORECAST,b.getLast().candleTime().plus(BAR),
                sum.divide(BigDecimal.valueOf(20),8,RoundingMode.HALF_UP),high(b,0,b.size()).subtract(low(b,0,b.size()))));
    }
    /** STR-223: position deadline is earlier of explicit holding duration and conservative 15:15 IST cutoff. */
    public Optional<ExitReading> timeExit(Instant enteredAt,Instant asOf,Duration maxHolding){
        if(enteredAt==null||asOf==null||maxHolding==null||maxHolding.isZero()||maxHolding.isNegative()
                ||maxHolding.compareTo(Duration.ofHours(6))>0||asOf.isBefore(enteredAt))return Optional.empty();
        var entry=enteredAt.atZone(INDIA);var date=entry.toLocalDate();
        if(entry.toLocalTime().isBefore(LocalTime.of(9,15))||!entry.toLocalTime().isBefore(LocalTime.of(15,30)))return Optional.empty();
        var cutoff=date.atTime(15,15).atZone(INDIA).toInstant();
        var durationDeadline=enteredAt.plus(maxHolding);var deadline=cutoff.isBefore(durationDeadline)?cutoff:durationDeadline;
        return Optional.of(new ExitReading(Rule.TIME_EXIT,!asOf.isBefore(deadline),deadline));
    }
    /** STR-225: pairwise direction-adjusted correlation, using synchronized 20-return windows.
     * An empty list represents an explicitly supplied empty portfolio; no claim of portfolio completeness.
     */
    public Optional<CorrelationReading> correlation(ScanContext proposed,Direction direction,List<Holding> holdings,double maxAllowed){
        var a=validated(proposed,21);
        if(a.isEmpty()||direction==null||holdings==null||holdings.size()>100||!Double.isFinite(maxAllowed)||maxAllowed<0||maxAllowed>1)return Optional.empty();
        double[] x=returns(a,20);if(sampleVol(x)<=0)return Optional.empty();
        double max=0;var ids=new HashSet<Long>();
        for(var holding:holdings){
            if(holding==null||holding.direction()==null)return Optional.empty();
            var other=holding.context();var b=validated(other,21);
            if(b.isEmpty()||!proposed.evaluatedAt().equals(other.evaluatedAt())||!ids.add(other.instrumentId()))return Optional.empty();
            for(int i=1;i<=21;i++)if(!a.get(a.size()-i).candleTime().equals(b.get(b.size()-i).candleTime()))return Optional.empty();
            double rho=pearson(x,returns(b,20));if(!Double.isFinite(rho))return Optional.empty();
            max=Math.max(max,direction==holding.direction()?rho:-rho);
        }
        return Optional.of(new CorrelationReading(Rule.CORRELATION_GATE,max<=maxAllowed,max,holdings.size()));
    }
    /** STR-226: hypothetical quantity constrained by ATR risk budget and explicit notional cap. */
    public Optional<SizingReading> volatilitySizing(ScanContext context,BigDecimal riskBudget,BigDecimal maxNotional){
        var b=validated(context,16);
        if(b.isEmpty()||!positive(riskBudget)||!positive(maxNotional))return Optional.empty();
        double atr=SwingIndicators.atr(b,b.size()-1,14);
        if(!Double.isFinite(atr)||atr<=0)return Optional.empty();
        BigDecimal risk=BigDecimal.valueOf(atr).multiply(BigDecimal.TWO).setScale(2,RoundingMode.UP);
        BigDecimal price=b.getLast().close();
        long qty=floorLong(riskBudget.divide(risk,0,RoundingMode.DOWN).min(maxNotional.divide(price,0,RoundingMode.DOWN)));
        return Optional.of(new SizingReading(Rule.VOLATILITY_SIZING,qty,risk,price.multiply(BigDecimal.valueOf(qty))));
    }
    /** STR-228: absolute opening gap relative to verified previous session close. */
    public Optional<GapReading> gapRisk(ScanContext context,LocalDate expectedPrior,MarketCandle prior,BigDecimal maxFraction){
        var b=validated(context,1);
        if(b.isEmpty()||!fraction(maxFraction,BigDecimal.ONE)||!validPrior(context,b,expectedPrior,prior))return Optional.empty();
        BigDecimal diff=b.getFirst().open().subtract(prior.close()).abs();
        BigDecimal fraction=diff.divide(prior.close(),12,RoundingMode.UP);
        return Optional.of(new GapReading(Rule.GAP_FILTER,diff.compareTo(prior.close().multiply(maxFraction))<=0,fraction));
    }
    /** STR-229: fresh bid/ask evidence, size at relevant top of book, spread and observed bar notional.
     * Close times volume is a notional proxy, not exact traded turnover.
     */
    public Optional<LiquidityReading> liquidity(ScanContext context,Direction direction,Quote quote,long requestedQuantity,
            BigDecimal maxSpreadFraction,BigDecimal minimumMeanBarNotional){
        var b=validated(context,20);
        if(b.isEmpty()||direction==null||quote==null||requestedQuantity<=0||!fraction(maxSpreadFraction,new BigDecimal("0.10"))
                ||!positive(minimumMeanBarNotional)||quote.instrumentId()!=context.instrumentId()
                ||!context.tradingSymbol().equals(quote.tradingSymbol())||!context.exchange().equals(quote.exchange())
                ||quote.asOf()==null||quote.asOf().isAfter(context.evaluatedAt())
                ||quote.asOf().isBefore(context.evaluatedAt().minusSeconds(5))
                ||!positive(quote.bid())||!positive(quote.ask())||quote.ask().compareTo(quote.bid())<0
                ||quote.bidSize()<=0||quote.askSize()<=0)return Optional.empty();
        BigDecimal spread=quote.ask().subtract(quote.bid()).multiply(BigDecimal.TWO);
        BigDecimal denominator=quote.ask().add(quote.bid()),sum=BigDecimal.ZERO;
        for(int i=b.size()-20;i<b.size();i++)sum=sum.add(b.get(i).close().multiply(BigDecimal.valueOf(b.get(i).volume())));
        BigDecimal mean=sum.divide(BigDecimal.valueOf(20),8,RoundingMode.DOWN);
        boolean allowed=spread.compareTo(denominator.multiply(maxSpreadFraction))<=0
                &&mean.compareTo(minimumMeanBarNotional)>=0&&requestedQuantity<=(direction==Direction.LONG?quote.askSize():quote.bidSize());
        return Optional.of(new LiquidityReading(Rule.LIQUIDITY_CHECK,allowed,spread.divide(denominator,12,RoundingMode.UP),mean));
    }
    /** STR-230: conservative proxy for next-bar participation, not observed future volume.
     * Include already reserved quantity and cap against both the five- and twenty-bar mean.
     */
    public Optional<ParticipationReading> participation(ScanContext context,BigDecimal maxFraction,long reservedQuantity){
        var b=validated(context,20);
        if(b.isEmpty()||!fraction(maxFraction,MAX_PARTICIPATION)||reservedQuantity<0)return Optional.empty();
        int n=b.size();
        BigDecimal mean5=volumeSum(b,n-5,n).divide(BigDecimal.valueOf(5),8,RoundingMode.DOWN);
        BigDecimal mean20=volumeSum(b,n-20,n).divide(BigDecimal.valueOf(20),8,RoundingMode.DOWN);
        long cap=floorLong(mean5.min(mean20).multiply(maxFraction));
        return Optional.of(new ParticipationReading(Rule.PARTICIPATION_LIMIT,cap,Math.max(0,cap-reservedQuantity)));
    }
    /** STR-231: offline quantity partition, no timing, venue selection, order submission or execution guarantee. */
    public Optional<SliceReading> slice(long requestedQuantity,long maxSliceQuantity,int maxSlices){
        if(requestedQuantity<=0||maxSliceQuantity<=0||maxSlices<=0||maxSlices>100)return Optional.empty();
        long count=(requestedQuantity-1)/maxSliceQuantity+1;
        if(count>maxSlices)return Optional.empty();
        long base=requestedQuantity/count,remainder=requestedQuantity%count;
        var result=new ArrayList<Long>();
        for(int i=0;i<count;i++)result.add(base+(i<remainder?1:0));
        return Optional.of(new SliceReading(Rule.SLICING_RESEARCH,result,requestedQuantity));
    }

    private static boolean positive(BigDecimal v){return v!=null&&v.signum()>0;}
    private static boolean fraction(BigDecimal v,BigDecimal max){return positive(v)&&v.compareTo(max)<=0;}
    private static long floorLong(BigDecimal v){return v.max(BigDecimal.ZERO).min(BigDecimal.valueOf(Long.MAX_VALUE)).setScale(0,RoundingMode.DOWN).longValueExact();}
    private static double[] returns(List<MarketCandle>b,int count){
        double[] x=new double[count];int start=b.size()-count;
        for(int i=0;i<count;i++){int k=start+i;x[i]=Math.log(b.get(k).close().doubleValue())-Math.log(b.get(k-1).close().doubleValue());}return x;
    }
    private static double mean(double[] x){double m=0;for(double v:x)m+=v/x.length;return m;}
    private static double sampleVol(double[] x){double m=mean(x),v=0;for(double a:x)v+=(a-m)*(a-m);return Math.sqrt(v/(x.length-1));}
    private static double pearson(double[] a,double[] b){
        double ma=mean(a),mb=mean(b),aa=0,bb=0,ab=0;
        for(int i=0;i<a.length;i++){double x=a[i]-ma,y=b[i]-mb;aa+=x*x;bb+=y*y;ab+=x*y;}
        return aa<=0||bb<=0?Double.NaN:Math.max(-1,Math.min(1,ab/Math.sqrt(aa*bb)));
    }
}
