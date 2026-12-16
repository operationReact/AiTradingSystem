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
 * STR-047 through STR-056. Isolated research rules over completed five-minute candles.
 * Direction is explicit; no scanner registration or execution adapter is provided.
 * The fixed windows and pattern thresholds are provisional intraday adaptations.
 */
public final class IntradayPriceActionResearchBatch {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    public enum Direction { LONG, SHORT }

    public enum Pattern {
        SUPPORT_RESISTANCE_BOUNCE("STR-047",11,true,true),
        SUPPORT_RESISTANCE_BREAK("STR-048",12,true,true),
        INSIDE_BAR("STR-049",3,true,true),
        ENGULFING("STR-050",4,true,true),
        HAMMER_REVERSAL("STR-051",5,true,false),
        SHOOTING_STAR("STR-052",5,false,true),
        MORNING_STAR("STR-053",5,true,false),
        EVENING_STAR("STR-054",5,false,true),
        DOJI_CONTEXT("STR-055",5,true,true),
        DOUBLE_TOP_BOTTOM("STR-056",8,true,true);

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
            case SUPPORT_RESISTANCE_BOUNCE -> bounce(oriented,n);
            case SUPPORT_RESISTANCE_BREAK -> breakout(oriented,n);
            case INSIDE_BAR -> inside(oriented,n);
            case ENGULFING -> engulfing(oriented,n);
            case HAMMER_REVERSAL, SHOOTING_STAR -> hammer(oriented,n);
            case MORNING_STAR, EVENING_STAR -> star(oriented,n);
            case DOJI_CONTEXT -> doji(oriented,n);
            case DOUBLE_TOP_BOTTOM -> doubleBottom(oriented,n);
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

    private static boolean falling(List<Bar> b,int end) {
        return b.get(end-2).close()>b.get(end-1).close() && b.get(end-1).close()>b.get(end).close();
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
    private static boolean baselineVolume(List<Bar> b,int n,int count,double multiple) {
        BigDecimal sum=BigDecimal.ZERO;
        for(int i=n-count;i<n;i++) sum=sum.add(BigDecimal.valueOf(b.get(i).volume()));
        return BigDecimal.valueOf(b.get(n).volume()).multiply(BigDecimal.valueOf(count))
                .compareTo(sum.multiply(BigDecimal.valueOf(multiple)))>=0;
    }

    /** Two distinct five-bar support tests, with a fresh rejection of that level. */
    private static int bounce(List<Bar> b,int n) {
        int p=lowIndex(b,n-10,n-5),q=lowIndex(b,n-5,n);
        double a=b.get(p).low(),c=b.get(q).low(),level=Math.min(a,c);
        double tolerance=Math.abs(level)*0.005;
        Bar s=b.get(n),prev=b.get(n-1);
        if(Math.abs(a-c)>tolerance || !s.bullish() || s.close()<=prev.close()
                || s.low()<level-Math.abs(level)*0.002 || s.low()>level+Math.abs(level)*0.003
                || prev.close()<=level || s.close()<=level || s.lowerWick()<s.body()*0.5)
            return -1;
        return lowIndex(b,n-10,n+1);
    }

    /** Fresh ten-bar boundary break with volume at least 1.5x previous ten-bar mean. */
    private static int breakout(List<Bar> b,int n) {
        Bar s=b.get(n);
        if(!s.bullish() || s.close()<=high(b,n-10,n) || b.get(n-1).close()>high(b,n-11,n-1)
                || !baselineVolume(b,n,10,1.5)) return -1;
        return n;
    }

    private static int inside(List<Bar> b,int n) {
        Bar mother=b.get(n-2),child=b.get(n-1),s=b.get(n);
        if(child.high()>=mother.high() || child.low()<=mother.low()
                || !s.bullish() || s.close()<=mother.high() || s.low()<=child.low()) return -1;
        return n-1;
    }

    private static int engulfing(List<Bar> b,int n) {
        Bar prev=b.get(n-1),s=b.get(n);
        if(!falling(b,n-1) || !prev.bearish() || !s.bullish()
                || s.open()>prev.close() || s.close()<=prev.open()) return -1;
        return lowIndex(b,n-1,n+1);
    }

    private static int hammer(List<Bar> b,int n) {
        Bar p=b.get(n-1),s=b.get(n);
        if(!falling(b,n-2) || p.range()<=0 || p.body()<=0 || p.body()>p.range()*0.35
                || p.lowerWick()<2*p.body() || p.upperWick()>p.range()*0.20
                || !s.bullish() || s.close()<=p.high() || s.low()<=p.low()) return -1;
        return n-1;
    }

    /** Three-candle star approximation without requiring gaps on five-minute bars. */
    private static int star(List<Bar> b,int n) {
        Bar first=b.get(n-2),middle=b.get(n-1),s=b.get(n);
        double midpoint=(first.open()+first.close())/2;
        if(!falling(b,n-2) || !first.bearish() || first.range()<=0 || first.body()<first.range()*0.60
                || middle.body()>first.body()*0.30 || Math.max(middle.open(),middle.close())>=midpoint
                || middle.low()>=first.low() || !s.bullish() || s.close()<=midpoint
                || s.close()<=middle.high() || s.low()<=middle.low()) return -1;
        return lowIndex(b,n-2,n+1);
    }

    private static int doji(List<Bar> b,int n) {
        Bar p=b.get(n-1),s=b.get(n);
        if(!falling(b,n-2) || p.range()<=0 || p.body()>p.range()*0.10
                || p.lowerWick()<p.range()*0.20 || p.upperWick()<p.range()*0.20
                || !s.bullish() || s.close()<=p.high() || s.low()<=p.low()) return -1;
        return n-1;
    }

    /** Two confirmed one-neighbour pivots four bars apart and a neckline break. */
    private static int doubleBottom(List<Bar> b,int n) {
        int p=n-6,q=n-2;
        double a=b.get(p).low(),c=b.get(q).low(),floor=Math.min(a,c);
        if(a>=b.get(p-1).low() || a>=b.get(p+1).low() || c>=b.get(q-1).low() || c>=b.get(q+1).low()
                || Math.abs(a-c)>Math.abs(floor)*0.005) return -1;
        double neckline=high(b,p+1,q);
        Bar s=b.get(n);
        if(neckline-Math.max(a,c)<Math.abs(floor)*0.01 || b.get(n-1).close()>neckline
                || !s.bullish() || s.close()<=neckline || s.low()<=floor) return -1;
        return a<=c?p:q;
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open()!=null && b.high()!=null && b.low()!=null && b.close()!=null
                && b.low().signum()>0 && b.high().compareTo(b.low())>=0
                && b.open().compareTo(b.low())>=0 && b.open().compareTo(b.high())<=0
                && b.close().compareTo(b.low())>=0 && b.close().compareTo(b.high())<=0
                && Double.isFinite(b.high().doubleValue()) && b.low().doubleValue()>0;
    }
}
