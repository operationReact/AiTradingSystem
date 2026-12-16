package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * STR-057 through STR-066. Isolated research rules over completed five-minute candles.
 * Direction is explicit; no scanner registration or execution adapter is provided.
 * The fixed windows and pattern thresholds are provisional intraday adaptations.
 */
public final class IntradayStructureVolumeResearchBatch {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    public enum Direction { LONG, SHORT }

    public enum Pattern {
        HEAD_SHOULDERS("STR-057",10,true,true),
        ASCENDING_TRIANGLE("STR-058",10,true,false),
        DESCENDING_TRIANGLE("STR-059",10,false,true),
        MARKET_STRUCTURE_BREAK("STR-060",8,true,true),
        FAIR_VALUE_GAP("STR-061",5,true,true),
        FIBONACCI_PULLBACK("STR-062",9,true,true),
        VOLUME_SPIKE("STR-063",12,true,true),
        OBV_TREND("STR-064",12,true,true),
        ACCUMULATION_DISTRIBUTION("STR-065",12,true,true),
        CHAIKIN_MONEY_FLOW("STR-066",21,true,true);

        private final String strategyId;
        private final int minimumCandles;
        private final boolean supportsLong;
        private final boolean supportsShort;

        Pattern(String strategyId,int minimumCandles,boolean supportsLong,boolean supportsShort) {
            this.strategyId=strategyId;
            this.minimumCandles=minimumCandles;
            this.supportsLong=supportsLong;
            this.supportsShort=supportsShort;
        }
        public String strategyId() { return strategyId; }
        public int minimumCandles() { return minimumCandles; }
        public boolean supports(Direction direction) {
            return direction == Direction.LONG ? supportsLong : direction == Direction.SHORT && supportsShort;
        }
    }

    public record Observation(Pattern pattern, Direction direction, long instrumentId,
            String tradingSymbol, Instant candleTime, BigDecimal referencePrice,
            BigDecimal invalidationPrice, BigDecimal hypotheticalTarget, List<String> reasons) {
        public Observation { reasons = List.copyOf(reasons); }
    }

    public Optional<Observation> evaluate(Pattern pattern,Direction direction,ScanContext context) {
        if (pattern == null || direction == null || !pattern.supports(direction)
                || context == null || !"NSE".equals(context.exchange()) || !"FIVE_MINUTE".equals(context.interval()))
            return Optional.empty();
        List<MarketCandle> all=context.candles();
        if (all.isEmpty()) return Optional.empty();
        MarketCandle latest=all.getLast();
        var date=latest.candleTime().atZone(INDIA).toLocalDate();
        var open=date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        var close=date.atTime(LocalTime.of(15,30)).atZone(INDIA).toInstant();
        var bars=all.stream().filter(b->b.candleTime().atZone(INDIA).toLocalDate().equals(date)).toList();
        if (bars.size()<pattern.minimumCandles() || bars.size()>75
                || context.evaluatedAt().isBefore(latest.candleTime().plus(BAR))
                || !context.evaluatedAt().isBefore(latest.candleTime().plus(BAR.multipliedBy(2)))
                || !context.evaluatedAt().isBefore(close)) return Optional.empty();
        var oriented=new ArrayList<Bar>(bars.size());
        for(int i=0;i<bars.size();i++) {
            MarketCandle b=bars.get(i);
            if (b.instrumentId()!=context.instrumentId() || !context.exchange().equals(b.exchange())
                    || !context.tradingSymbol().equals(b.tradingSymbol()) || !context.interval().equals(b.interval())
                    || !open.plus(BAR.multipliedBy(i)).equals(b.candleTime()) || b.volume()<=0
                    || !validPrices(b)) return Optional.empty();
            oriented.add(Bar.of(b,direction));
        }
        return evaluateValidated(pattern,direction,context,bars,oriented);
    }

    /** Only the dispatcher's unforgeable, immutable, fully validated session may use this path. */
    Optional<Observation> evaluatePrepared(Pattern pattern,Direction direction,
            IntradayDirectionalResearchScanner.PreparedSession prepared) {
        if(pattern==null || direction==null || !pattern.supports(direction)
                || prepared==null || prepared.size()<pattern.minimumCandles()) return Optional.empty();
        var context=prepared.context();
        var bars=context.candles();
        var oriented=new ArrayList<Bar>(bars.size());
        for(var bar:bars) oriented.add(Bar.of(bar,direction));
        return evaluateValidated(pattern,direction,context,bars,oriented);
    }

    private Optional<Observation> evaluateValidated(Pattern pattern,Direction direction,ScanContext context,
            List<MarketCandle> bars,List<Bar> oriented) {
        var latest=bars.getLast();
        int n=oriented.size()-1;
        int stopIndex=switch(pattern) {
            case HEAD_SHOULDERS -> shoulders(oriented,n);
            case ASCENDING_TRIANGLE, DESCENDING_TRIANGLE -> triangle(oriented,n);
            case MARKET_STRUCTURE_BREAK -> structure(oriented,n);
            case FAIR_VALUE_GAP -> gap(oriented,n);
            case FIBONACCI_PULLBACK -> fibonacci(oriented,n);
            case VOLUME_SPIKE -> volumeSpike(oriented,n);
            case OBV_TREND -> obvTrend(oriented,n);
            case ACCUMULATION_DISTRIBUTION -> accumulation(oriented,n);
            case CHAIKIN_MONEY_FLOW -> chaikin(oriented,n);
        };
        if(stopIndex<0) return Optional.empty();
        boolean isLong=direction==Direction.LONG;
        BigDecimal stop=(isLong?bars.get(stopIndex).low():bars.get(stopIndex).high())
                .setScale(2,isLong?RoundingMode.DOWN:RoundingMode.UP);
        BigDecimal entry=latest.close();
        BigDecimal risk=isLong?entry.subtract(stop):stop.subtract(entry);
        if(stop.signum()<=0 || risk.signum()<=0) return Optional.empty();
        BigDecimal target=(isLong?entry.add(risk.multiply(BigDecimal.TWO)):entry.subtract(risk.multiply(BigDecimal.TWO)))
                .setScale(2,RoundingMode.HALF_UP);
        if(target.signum()<=0 || (isLong?target.compareTo(entry)<=0:target.compareTo(entry)>=0)) return Optional.empty();
        return Optional.of(new Observation(pattern,direction,context.instrumentId(),context.tradingSymbol(),
                latest.candleTime(),entry,stop,target,List.of(pattern.strategyId(),pattern.name(),
                "COMPLETE_SESSION_PREFIX","DIRECTION_EXPLICIT","RESEARCH_ONLY")));
    }

    // Reflect bearish OHLC to the same bullish geometry, preserving high >= low.
    // Geometry uses finite doubles; output risk prices come from original BigDecimal candles.
    private record Bar(double open,double high,double low,double close,long volume) {
        static Bar of(MarketCandle b,Direction d) {
            return d==Direction.LONG
                    ?new Bar(b.open().doubleValue(),b.high().doubleValue(),b.low().doubleValue(),b.close().doubleValue(),b.volume())
                    :new Bar(-b.open().doubleValue(),-b.low().doubleValue(),-b.high().doubleValue(),-b.close().doubleValue(),b.volume());
        }
        double range() { return high-low; }
        double body() { return Math.abs(close-open); }
        double lowerWick() { return Math.min(open,close)-low; }
        double upperWick() { return high-Math.max(open,close); }
        boolean bullish() { return close>open; }
        boolean bearish() { return close<open; }
    }

    private static int lowIndex(List<Bar> b,int start,int end) {
        int at=start;
        for(int i=start+1;i<end;i++) if(b.get(i).low()<b.get(at).low()) at=i;
        return at;
    }
    private static double high(List<Bar> b,int start,int end) {
        double h=b.get(start).high();
        for(int i=start+1;i<end;i++) h=Math.max(h,b.get(i).high());
        return h;
    }
    private static double low(List<Bar> b,int start,int end) { return b.get(lowIndex(b,start,end)).low(); }
    private static boolean pivotLow(List<Bar> b,int i) {
        return b.get(i).low()<b.get(i-1).low() && b.get(i).low()<b.get(i+1).low();
    }
    private static boolean pivotHigh(List<Bar> b,int i) {
        return b.get(i).high()>b.get(i-1).high() && b.get(i).high()>b.get(i+1).high();
    }
    private static boolean baselineVolume(List<Bar> b,int n,int count,double multiple) {
        BigDecimal sum=BigDecimal.ZERO;
        for(int i=n-count;i<n;i++) sum=sum.add(BigDecimal.valueOf(b.get(i).volume()));
        return BigDecimal.valueOf(b.get(n).volume()).multiply(BigDecimal.valueOf(count))
                .compareTo(sum.multiply(BigDecimal.valueOf(multiple)))>=0;
    }

    /** Inverse head and shoulders in oriented prices, with three prior confirmed pivots. */
    private static int shoulders(List<Bar> b,int n) {
        int l=n-8,h=n-5,r=n-2;
        if(!pivotLow(b,l)||!pivotLow(b,h)||!pivotLow(b,r)) return -1;
        double left=b.get(l).low(),head=b.get(h).low(),right=b.get(r).low();
        double scale=Math.abs(head);
        double neck1=high(b,l+1,h),neck2=high(b,h+1,r),neck=Math.max(neck1,neck2);
        Bar s=b.get(n);
        if(Math.abs(left-right)>scale*0.01 || Math.min(left,right)-head<scale*0.01
                || Math.abs(neck1-neck2)>scale*0.01 || neck-Math.max(left,right)<scale*0.01
                || b.get(n-1).close()>neck || !s.bullish() || s.close()<=neck || s.low()<=right)
            return -1;
        return r;
    }

    /** Three three-bar blocks, near-horizontal resistance and strictly rising support. */
    private static int triangle(List<Bar> b,int n) {
        double a=high(b,n-9,n-6),m=high(b,n-6,n-3),z=high(b,n-3,n);
        double x=low(b,n-9,n-6),y=low(b,n-6,n-3),w=low(b,n-3,n);
        double ceiling=Math.max(a,Math.max(m,z)),floor=Math.min(a,Math.min(m,z));
        Bar s=b.get(n);
        if(ceiling-floor>Math.abs(ceiling)*0.005 || !(x<y && y<w)
                || z-w<=0 || z-w>(a-x)*0.60 || !s.bullish()
                || s.close()<=ceiling || s.low()<=w || !baselineVolume(b,n,9,1.5)) return -1;
        return lowIndex(b,n-3,n);
    }

    /** Two descending confirmed pivot highs, then a first close above the latest pivot. */
    private static int structure(List<Bar> b,int n) {
        int a=n-6,z=n-3;
        if(!pivotHigh(b,a)||!pivotHigh(b,z)||b.get(z).high()>=b.get(a).high()) return -1;
        double level=b.get(z).high();
        for(int i=z+1;i<n;i++) if(b.get(i).close()>level) return -1;
        Bar s=b.get(n);
        if(!s.bullish()||s.close()<=level||s.close()>=b.get(a).high()) return -1;
        return lowIndex(b,z+1,n+1);
    }

    /** Three-candle nonoverlap, subsequent partial retest, then confirmed recovery. */
    private static int gap(List<Bar> b,int n) {
        Bar first=b.get(n-4),impulse=b.get(n-3),third=b.get(n-2),retest=b.get(n-1),s=b.get(n);
        double lower=first.high(),upper=third.low();
        if(upper-lower<Math.abs(lower)*0.001 || !impulse.bullish()
                || impulse.range()<=0 || impulse.body()<impulse.range()*0.60
                || retest.low()<=lower || retest.low()>=upper || retest.close()>upper
                || !s.bullish() || s.close()<=Math.max(upper,retest.high()) || s.low()<=lower) return -1;
        return lowIndex(b,n-1,n+1);
    }

    /** Four rising closes followed by three declining closes and a 38.2–61.8% retracement. */
    private static int fibonacci(List<Bar> b,int n) {
        int start=n-8,peak=n-4;
        for(int i=start+1;i<=peak;i++) if(b.get(i).close()<=b.get(i-1).close()) return -1;
        for(int i=peak+1;i<n;i++) if(b.get(i).close()>=b.get(i-1).close()) return -1;
        double base=b.get(start).close(),top=b.get(peak).close(),gain=top-base;
        int floor=lowIndex(b,peak+1,n);
        double depth=top-b.get(floor).low();
        Bar s=b.get(n);
        if(gain<Math.abs(base)*0.02 || depth<gain*0.382 || depth>gain*0.618
                || !s.bullish() || s.close()<=b.get(n-1).high() || s.close()>=top
                || s.low()<=b.get(floor).low()) return -1;
        return floor;
    }

    /** Abnormal volume plus strong close through a five-bar boundary. */
    private static int volumeSpike(List<Bar> b,int n) {
        Bar s=b.get(n);
        if(!baselineVolume(b,n,10,2.0) || baselineVolume(b,n-1,10,2.0)
                || !s.bullish() || s.range()<=0 || s.body()<s.range()*0.60
                || s.close()<=high(b,n-5,n) || s.upperWick()>s.range()*0.20) return -1;
        return n;
    }

    private static double obvChange(List<Bar> b,int i) {
        return Math.signum(b.get(i).close()-b.get(i-1).close())*b.get(i).volume();
    }
    private static double flow(Bar b) {
        return b.range()==0?0:((b.close()-b.low())-(b.high()-b.close()))/b.range()*b.volume();
    }
    private static double sum(List<Bar> b,int start,int end,boolean obv) {
        double total=0;
        for(int i=start;i<end;i++) total+=obv?obvChange(b,i):flow(b.get(i));
        return total;
    }

    /** Fresh positive rolling five-change OBV slope with positive longer-window slope. */
    private static int obvTrend(List<Bar> b,int n) {
        double previous=sum(b,n-5,n,true),current=sum(b,n-4,n+1,true);
        Bar s=b.get(n);
        if(!Double.isFinite(current) || previous>0 || current<=0 || sum(b,n-9,n+1,true)<=0
                || !s.bullish() || s.close()<=b.get(n-1).close()) return -1;
        return lowIndex(b,n-4,n+1);
    }

    /** Fresh positive five-bar accumulation/distribution slope with ten-bar confirmation. */
    private static int accumulation(List<Bar> b,int n) {
        double previous=sum(b,n-5,n,false),current=sum(b,n-4,n+1,false);
        Bar s=b.get(n);
        if(!Double.isFinite(current) || previous>0 || current<=0 || sum(b,n-9,n+1,false)<=0
                || !s.bullish() || s.close()<=b.get(n-1).close() || s.close()<=high(b,n-3,n)) return -1;
        return lowIndex(b,n-4,n+1);
    }

    private static double cmf(List<Bar> b,int end) {
        double volume=0;
        for(int i=end-19;i<=end;i++) volume+=b.get(i).volume();
        return sum(b,end-19,end+1,false)/volume;
    }

    /** Fresh Chaikin money flow(20) crossover above +0.10, with directional price confirmation. */
    private static int chaikin(List<Bar> b,int n) {
        double previous=cmf(b,n-1),current=cmf(b,n);
        Bar s=b.get(n);
        if(!Double.isFinite(previous)||!Double.isFinite(current)||previous>0.10||current<=0.10
                || !s.bullish() || s.close()<=b.get(n-1).close()) return -1;
        return lowIndex(b,n-4,n+1);
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open()!=null && b.high()!=null && b.low()!=null && b.close()!=null
                && b.low().signum()>0 && b.high().compareTo(b.low())>=0
                && b.open().compareTo(b.low())>=0 && b.open().compareTo(b.high())<=0
                && b.close().compareTo(b.low())>=0 && b.close().compareTo(b.high())<=0
                && Double.isFinite(b.high().doubleValue()) && b.low().doubleValue()>0;
    }
}
