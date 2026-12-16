package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.LocalDate;
import java.util.TreeMap;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * STR-067 through STR-081. Isolated research rules over completed five-minute candles.
 * Direction is explicit; no scanner registration or execution adapter is provided.
 * The fixed windows and pattern thresholds are provisional intraday adaptations.
 */
public final class IntradayVolumeVolatilityResearchBatch {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration BAR = Duration.ofMinutes(5);

    public enum Direction { LONG, SHORT }

    public enum Pattern {
        MONEY_FLOW_INDEX("STR-067",16,true,true),
        VOLUME_PROFILE_REVERSION("STR-068",21,true,false),
        VWAP_BAND_BREAKOUT("STR-069",21,true,true),
        ANCHORED_VWAP_RECLAIM("STR-070",12,true,true),
        UNUSUAL_VOLUME("STR-071",21,false,false),
        LIQUIDITY_SWEEP("STR-072",12,true,true),
        DELIVERY_VOLUME_BREAKOUT("STR-073",11,true,false),
        ATR_BREAKOUT("STR-074",22,true,true),
        ATR_TRAILING_STOP("STR-075",16,true,true),
        BOLLINGER_SQUEEZE("STR-076",21,true,true),
        KELTNER_SQUEEZE("STR-077",21,true,true),
        VOLATILITY_CONTRACTION("STR-078",16,true,true),
        HISTORICAL_VOLATILITY_REGIME("STR-079",31,false,false),
        VOLATILITY_EXPANSION("STR-080",22,true,true),
        RANGE_COMPRESSION("STR-081",5,true,true);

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

    /** Only entry-pattern rules are dispatched here. Controls and analytics use their own typed methods. */
    public Optional<Observation> evaluate(Pattern pattern,Direction direction,ScanContext context) {
        if(pattern==null || direction==null || !pattern.supports(direction)) return Optional.empty();
        var bars=validated(context,pattern.minimumCandles());
        if(bars.isEmpty()) return Optional.empty();
        return evaluateValidated(pattern,direction,context,bars,
                bars.stream().map(b->OrientedResearchBar.of(b,direction==Direction.LONG)).toList());
    }

    Optional<Observation> evaluatePrepared(Pattern pattern,Direction direction,
            IntradayDirectionalResearchScanner.PreparedSession prepared) {
        if(pattern==null||direction==null||!pattern.supports(direction)||prepared==null
                ||prepared.size()<pattern.minimumCandles())return Optional.empty();
        return evaluateValidated(pattern,direction,prepared.context(),prepared.context().candles(),
                prepared.geometry(direction==Direction.LONG));
    }

    private Optional<Observation> evaluateValidated(Pattern pattern,Direction direction,ScanContext context,
            List<MarketCandle> bars,List<OrientedResearchBar> oriented) {
        int n=bars.size()-1;
        int stopIndex=switch(pattern) {
            case MONEY_FLOW_INDEX -> mfiRecovery(oriented,n);
            case VOLUME_PROFILE_REVERSION -> profileReversion(bars,oriented,n);
            case VWAP_BAND_BREAKOUT -> vwapBreakout(oriented,n);
            case ANCHORED_VWAP_RECLAIM -> anchoredReclaim(oriented,n);
            case LIQUIDITY_SWEEP -> sweep(oriented,n);
            case ATR_BREAKOUT -> atrBreakout(bars,oriented,n);
            case BOLLINGER_SQUEEZE -> bollinger(oriented,n);
            case KELTNER_SQUEEZE -> keltner(bars,oriented,n);
            case VOLATILITY_CONTRACTION -> contraction(oriented,n);
            case VOLATILITY_EXPANSION -> expansion(bars,oriented,n);
            case RANGE_COMPRESSION -> compression(oriented,n);
            case UNUSUAL_VOLUME,DELIVERY_VOLUME_BREAKOUT,ATR_TRAILING_STOP,HISTORICAL_VOLATILITY_REGIME -> -1;
        };
        BigDecimal target=pattern==Pattern.VOLUME_PROFILE_REVERSION?profilePoc(bars,n):null;
        return observation(pattern,direction,context,bars,stopIndex,target);
    }

    private static List<MarketCandle> validated(ScanContext context,int minimum) {
        if(context==null || !"NSE".equals(context.exchange()) || !"FIVE_MINUTE".equals(context.interval())) return List.of();
        List<MarketCandle> all=context.candles();
        if(all.isEmpty()) return List.of();
        MarketCandle latest=all.getLast();
        var date=latest.candleTime().atZone(INDIA).toLocalDate();
        var open=date.atTime(LocalTime.of(9,15)).atZone(INDIA).toInstant();
        var close=date.atTime(LocalTime.of(15,30)).atZone(INDIA).toInstant();
        var bars=all.stream().filter(b->b.candleTime().atZone(INDIA).toLocalDate().equals(date)).toList();
        if(bars.size()<minimum || bars.size()>75
                || context.evaluatedAt().isBefore(latest.candleTime().plus(BAR))
                || !context.evaluatedAt().isBefore(latest.candleTime().plus(BAR.multipliedBy(2)))
                || !context.evaluatedAt().isBefore(close)) return List.of();
        for(int i=0;i<bars.size();i++) {
            MarketCandle b=bars.get(i);
            if(b.instrumentId()!=context.instrumentId() || !context.exchange().equals(b.exchange())
                    || !context.tradingSymbol().equals(b.tradingSymbol()) || !context.interval().equals(b.interval())
                    || !open.plus(BAR.multipliedBy(i)).equals(b.candleTime()) || b.volume()<=0 || !validPrices(b)) return List.of();
        }
        return bars;
    }

    private static Optional<Observation> observation(Pattern pattern,Direction direction,ScanContext context,
            List<MarketCandle> bars,int stopIndex,BigDecimal meanTarget) {
        if(stopIndex<0) return Optional.empty();
        boolean isLong=direction==Direction.LONG;
        var latest=bars.getLast();
        BigDecimal stop=(isLong?bars.get(stopIndex).low():bars.get(stopIndex).high())
                .setScale(2,isLong?RoundingMode.DOWN:RoundingMode.UP);
        BigDecimal entry=latest.close();
        BigDecimal risk=isLong?entry.subtract(stop):stop.subtract(entry);
        if(stop.signum()<=0 || risk.signum()<=0) return Optional.empty();
        BigDecimal target=meanTarget!=null?meanTarget.setScale(2,RoundingMode.DOWN):
                (isLong?entry.add(risk.multiply(BigDecimal.TWO)):entry.subtract(risk.multiply(BigDecimal.TWO)))
                .setScale(2,RoundingMode.HALF_UP);
        BigDecimal reward=isLong?target.subtract(entry):entry.subtract(target);
        if(target.signum()<=0 || reward.compareTo(risk)<0) return Optional.empty();
        return Optional.of(new Observation(pattern,direction,context.instrumentId(),context.tradingSymbol(),
                latest.candleTime(),entry,stop,target,List.of(pattern.strategyId(),pattern.name(),
                "COMPLETE_SESSION_PREFIX","DIRECTION_EXPLICIT","RESEARCH_ONLY",
                meanTarget!=null?"REFERENCE_TARGET_AT_LEAST_1R":"HYPOTHETICAL_2R_TARGET")));
    }

    // Reflect bearish OHLC to the same bullish geometry, preserving high >= low.
    // Geometry uses finite doubles; output risk prices come from original BigDecimal candles.

    private static int lowIndex(List<OrientedResearchBar> b,int start,int end) {
        int at=start;
        for(int i=start+1;i<end;i++) if(b.get(i).low()<b.get(at).low()) at=i;
        return at;
    }
    private static double high(List<OrientedResearchBar> b,int start,int end) {
        double h=b.get(start).high();
        for(int i=start+1;i<end;i++) h=Math.max(h,b.get(i).high());
        return h;
    }
    private static double low(List<OrientedResearchBar> b,int start,int end) { return b.get(lowIndex(b,start,end)).low(); }
    private static boolean pivotLow(List<OrientedResearchBar> b,int i) {
        return b.get(i).low()<b.get(i-1).low() && b.get(i).low()<b.get(i+1).low();
    }
    private static boolean pivotHigh(List<OrientedResearchBar> b,int i) {
        return b.get(i).high()>b.get(i-1).high() && b.get(i).high()>b.get(i+1).high();
    }
    private static boolean baselineVolume(List<OrientedResearchBar> b,int n,int count,double multiple) {
        BigDecimal sum=BigDecimal.ZERO;
        for(int i=n-count;i<n;i++) sum=sum.add(BigDecimal.valueOf(b.get(i).volume()));
        return BigDecimal.valueOf(b.get(n).volume()).multiply(BigDecimal.valueOf(count))
                .compareTo(sum.multiply(BigDecimal.valueOf(multiple)))>=0;
    }

    private static double typical(OrientedResearchBar b) { return b.high()/3+b.low()/3+b.close()/3; }
    private static double mfi(List<OrientedResearchBar> b,int n) {
        double up=0,down=0;
        for(int i=n-13;i<=n;i++) {
            double t=typical(b.get(i)),p=typical(b.get(i-1));
            double flow=Math.abs(t)*b.get(i).volume();
            if(t>p) up+=flow; else if(t<p) down+=flow;
        }
        if(!Double.isFinite(up)||!Double.isFinite(down)) return Double.NaN;
        return up+down==0?50:100*(up/(up+down));
    }
    private static int mfiRecovery(List<OrientedResearchBar> b,int n) {
        double prev=mfi(b,n-1),now=mfi(b,n);
        return Double.isFinite(prev)&&Double.isFinite(now)&&prev<=20&&now>20&&now<=50
                &&b.get(n).bullish()&&b.get(n).close()>b.get(n-1).close()?lowIndex(b,n-1,n+1):-1;
    }

    // Candle typical-price volume histogram proxy, NOT exchange trade-at-price volume profile.
    // Bin width is 0.5% of session opening price, with deterministic lowest-bin tie break.
    private static BigDecimal profilePoc(List<MarketCandle> bars,int n) {
        BigDecimal width=bars.getFirst().open().multiply(new BigDecimal("0.005"));
        var bins=new TreeMap<BigDecimal,BigDecimal>();
        for(int i=n-20;i<n;i++) {
            var b=bars.get(i);
            BigDecimal bin=b.high().add(b.low()).add(b.close()).divide(width.multiply(BigDecimal.valueOf(3)),0,RoundingMode.FLOOR);
            bins.merge(bin,BigDecimal.valueOf(b.volume()),BigDecimal::add);
        }
        BigDecimal best=null,max=BigDecimal.valueOf(-1);
        for(var e:bins.entrySet()) if(e.getValue().compareTo(max)>0) {best=e.getKey();max=e.getValue();}
        return best.add(new BigDecimal("0.5")).multiply(width);
    }
    private static int profileReversion(List<MarketCandle> bars,List<OrientedResearchBar> b,int n) {
        double poc=profilePoc(bars,n).doubleValue();
        OrientedResearchBar p=b.get(n-1),s=b.get(n);
        return p.close()<=poc*0.99&&s.bullish()&&s.close()>p.high()&&s.close()<poc
                &&s.low()>p.low()?n:-1;
    }

    private record Band(double mean,double deviation) {}
    private static Band weighted(List<OrientedResearchBar> b,int from,int to) {
        double total=0,weight=0;
        for(int i=from;i<=to;i++) {var x=b.get(i); total+=typical(x)*x.volume();weight+=x.volume();}
        double mean=total/weight,variance=0;
        for(int i=from;i<=to;i++) {var x=b.get(i);double d=typical(x)-mean;variance+=d*d*x.volume();}
        return new Band(mean,Math.sqrt(variance/weight));
    }
    private static int vwapBreakout(List<OrientedResearchBar> b,int n) {
        Band p=weighted(b,0,n-1),s=weighted(b,0,n);
        OrientedResearchBar x=b.get(n);
        return p.deviation()>0&&s.deviation()>0&&b.get(n-1).close()<=p.mean()+2*p.deviation()
                &&x.close()>s.mean()+2*s.deviation()&&x.bullish()&&baselineVolume(b,n,10,1.25)?n:-1;
    }
    private static int anchoredReclaim(List<OrientedResearchBar> b,int n) {
        int anchor=-1;
        for(int i=n-4;i>=Math.max(2,n-20);i--) {
            double l=b.get(i).low();
            if(l<b.get(i-1).low()&&l<b.get(i-2).low()&&l<b.get(i+1).low()&&l<b.get(i+2).low()){anchor=i;break;}
        }
        if(anchor<0) return -1;
        for(int i=anchor+1;i<=n;i++) if(b.get(i).low()<=b.get(anchor).low()) return -1;
        for(int i=n-3;i<n;i++) if(b.get(i).close()>=weighted(b,anchor,i).mean()) return -1;
        OrientedResearchBar x=b.get(n);double v=weighted(b,anchor,n).mean();
        return x.bullish()&&x.close()>v&&x.low()<=v&&baselineVolume(b,n,5,1.0)?lowIndex(b,n-3,n+1):-1;
    }

    // OHLC sweep proxy only; no claim of order-book liquidity or stop orders.
    private static int sweep(List<OrientedResearchBar> b,int n) {
        double floor=low(b,n-11,n-1);
        OrientedResearchBar p=b.get(n-1),s=b.get(n);
        return p.low()<floor&&p.close()>floor&&p.range()>0&&p.lowerWick()>=p.range()*0.50
                &&s.bullish()&&s.close()>p.high()&&s.low()>p.low()?n-1:-1;
    }

    private static int atrBreakout(List<MarketCandle> raw,List<OrientedResearchBar> b,int n) {
        double atr=SwingIndicators.atr(raw,n-1,14),h=high(b,n-20,n);
        OrientedResearchBar s=b.get(n);
        return Double.isFinite(atr)&&atr>0&&b.get(n-1).close()<=high(b,n-21,n-1)
                &&s.bullish()&&s.close()>h+0.25*atr?n:-1;
    }

    private static Band simple(List<OrientedResearchBar> b,int n,int period) {
        double mean=0;
        for(int i=n-period+1;i<=n;i++) mean+=b.get(i).close()/period;
        double variance=0;
        for(int i=n-period+1;i<=n;i++) {double d=b.get(i).close()-mean;variance+=d*d/period;}
        return new Band(mean,Math.sqrt(variance));
    }
    private static int bollinger(List<OrientedResearchBar> b,int n) {
        Band p=simple(b,n-1,20),s=simple(b,n,20);
        OrientedResearchBar x=b.get(n);
        return p.deviation()>0&&4*p.deviation()<=Math.abs(p.mean())*0.01
                &&s.deviation()>=1.2*p.deviation()&&x.bullish()&&x.close()>p.mean()+2*p.deviation()
                &&b.get(n-1).close()<=p.mean()+2*p.deviation()?n:-1;
    }
    private static double ema(List<OrientedResearchBar> b,int n) {
        double value=simple(b,19,20).mean();
        for(int i=20;i<=n;i++) value+=2.0/21*(b.get(i).close()-value);
        return value;
    }
    private static int keltner(List<MarketCandle> raw,List<OrientedResearchBar> b,int n) {
        Band p=simple(b,n-1,20),s=simple(b,n,20);
        double pe=ema(b,n-1),e=ema(b,n),pa=SwingIndicators.atr(raw,n-1,10),a=SwingIndicators.atr(raw,n,10);
        OrientedResearchBar x=b.get(n);
        return pa>0&&a>0&&Double.isFinite(a)&&p.deviation()>0
                &&p.mean()+2*p.deviation()<=pe+1.5*pa&&p.mean()-2*p.deviation()>=pe-1.5*pa
                &&s.mean()+2*s.deviation()>e+1.5*a&&x.bullish()&&x.close()>e+1.5*a?n:-1;
    }
    private static double volume(List<OrientedResearchBar> b,int from,int to) {
        double total=0;for(int i=from;i<to;i++) total+=b.get(i).volume();return total;
    }
    private static int contraction(List<OrientedResearchBar> b,int n) {
        int a=n-15,m=n-10,z=n-5;
        double l1=low(b,a,m),l2=low(b,m,z),l3=low(b,z,n);
        double w1=high(b,a,m)-l1,w2=high(b,m,z)-l2,w3=high(b,z,n)-l3;
        double v1=volume(b,a,m),v2=volume(b,m,z),v3=volume(b,z,n);
        OrientedResearchBar x=b.get(n);
        return l1<l2&&l2<l3&&w3>0&&w2<=0.75*w1&&w3<=0.75*w2
                &&v1>v2&&v2>v3&&x.bullish()&&x.close()>high(b,a,n)
                &&baselineVolume(b,n,5,1.5)?lowIndex(b,z,n):-1;
    }
    private static int expansion(List<MarketCandle> raw,List<OrientedResearchBar> b,int n) {
        double p=SwingIndicators.atr(raw,n-1,20),s=SwingIndicators.atr(raw,n,20);
        double pf=SwingIndicators.atr(raw,n-1,5),sf=SwingIndicators.atr(raw,n,5);
        OrientedResearchBar x=b.get(n);
        return p>0&&s>0&&pf/p<1.5&&sf/s>=1.5&&x.bullish()&&x.close()>high(b,n-5,n)?n:-1;
    }
    private static int compression(List<OrientedResearchBar> b,int n) {
        OrientedResearchBar mother=b.get(n-4),s=b.get(n);
        for(int i=n-3;i<n;i++) if(b.get(i).high()>=mother.high()||b.get(i).low()<=mother.low()) return -1;
        double h=high(b,n-3,n),l=low(b,n-3,n);
        return mother.range()>0&&h-l>0&&h-l<=mother.range()*0.50&&s.bullish()
                &&s.close()>mother.high()&&s.low()>l?lowIndex(b,n-3,n):-1;
    }

    /** STR-071 is a directionless alert, not an entry signal. */
    public record VolumeAlert(Pattern pattern,Instant candleTime,double ratio,double zScore) {}
    public Optional<VolumeAlert> unusualVolume(ScanContext context) {
        var b=validated(context,21);if(b.isEmpty()) return Optional.empty();
        int n=b.size()-1;double mean=0,variance=0;
        for(int i=n-20;i<n;i++) mean+=b.get(i).volume()/20.0;
        for(int i=n-20;i<n;i++) {double d=b.get(i).volume()-mean;variance+=d*d/20;}
        double std=Math.sqrt(variance),ratio=b.get(n).volume()/mean;
        if(std<=0||ratio<2) return Optional.empty();
        double z=(b.get(n).volume()-mean)/std;
        return Double.isFinite(z)&&z>=3?Optional.of(new VolumeAlert(Pattern.UNUSUAL_VOLUME,b.get(n).candleTime(),ratio,z)):Optional.empty();
    }

    /** STR-079: descriptive realized-volatility regime from 10/30 close-to-close log returns. */
    public enum Regime { LOW,NORMAL,HIGH }
    public record RegimeReading(Pattern pattern,Instant candleTime,Regime regime,double fastVol,double slowVol) {}
    public Optional<RegimeReading> volatilityRegime(ScanContext context) {
        var b=validated(context,31);if(b.isEmpty()) return Optional.empty();
        double fast=logVol(b,10),slow=logVol(b,30);
        if(!Double.isFinite(fast)||!Double.isFinite(slow)||slow<=0) return Optional.empty();
        double ratio=fast/slow;
        return Optional.of(new RegimeReading(Pattern.HISTORICAL_VOLATILITY_REGIME,b.getLast().candleTime(),
                ratio>=1.5?Regime.HIGH:ratio<=0.67?Regime.LOW:Regime.NORMAL,fast,slow));
    }
    private static double logVol(List<MarketCandle> b,int count) {
        double[] returns=new double[count];int start=b.size()-count;double mean=0;
        for(int i=0;i<count;i++) {int k=start+i;returns[i]=Math.log(b.get(k).close().doubleValue())-Math.log(b.get(k-1).close().doubleValue());mean+=returns[i]/count;}
        double v=0;for(double r:returns) v+=(r-mean)*(r-mean)/count;return Math.sqrt(v);
    }

    /** STR-073 needs real published delivery quantities, not a traded-volume proxy. */
    public record DeliveryDay(LocalDate session,long instrumentId,String tradingSymbol,String exchange,
            BigDecimal high,long tradedQuantity,long deliveredQuantity,Instant publishedAt) {}
    public Optional<Observation> deliveryBreakout(ScanContext context,List<LocalDate> expectedSessions,List<DeliveryDay> history) {
        var b=validated(context,11);if(b.isEmpty()||expectedSessions==null||history==null||expectedSessions.size()!=5||history.size()!=5) return Optional.empty();
        LocalDate date=b.getLast().candleTime().atZone(INDIA).toLocalDate(),prev=null;
        Instant open=b.getFirst().candleTime();BigDecimal total=BigDecimal.ZERO;
        for(int i=0;i<5;i++) {
            LocalDate day=expectedSessions.get(i);DeliveryDay d=history.get(i);
            if(day==null||d==null||!day.equals(d.session())||!day.isBefore(date)||day.isBefore(date.minusDays(14))
                    ||(prev!=null&&(!day.isAfter(prev)||day.isAfter(prev.plusDays(7))))
                    ||d.instrumentId()!=context.instrumentId()||!context.tradingSymbol().equals(d.tradingSymbol())
                    ||!context.exchange().equals(d.exchange())||d.high()==null||d.high().signum()<=0
                    ||d.tradedQuantity()<=0||d.deliveredQuantity()<0||d.deliveredQuantity()>d.tradedQuantity()
                    ||d.publishedAt()==null||d.publishedAt().isBefore(day.atTime(15,30).atZone(INDIA).toInstant())
                    ||d.publishedAt().isAfter(open)) return Optional.empty();
            if(i<4) total=total.add(BigDecimal.valueOf(d.deliveredQuantity()));prev=day;
        }
        DeliveryDay last=history.getLast();
        BigDecimal delivery=BigDecimal.valueOf(last.deliveredQuantity());
        if(prev.isBefore(date.minusDays(7))||total.signum()<=0
                ||delivery.multiply(BigDecimal.valueOf(4)).compareTo(total.multiply(new BigDecimal("1.5")))<0
                ||delivery.multiply(BigDecimal.TWO).compareTo(BigDecimal.valueOf(last.tradedQuantity()))<0) return Optional.empty();
        int n=b.size()-1;var latest=b.getLast();
        for(int i=0;i<n;i++) if(b.get(i).close().compareTo(last.high())>0) return Optional.empty();
        var oriented=b.stream().map(x->OrientedResearchBar.of(x,true)).toList();
        if(latest.close().compareTo(last.high())<=0||latest.close().compareTo(latest.open())<=0||!baselineVolume(oriented,n,10,1)) return Optional.empty();
        return observation(Pattern.DELIVERY_VOLUME_BREAKOUT,Direction.LONG,context,b,lowIndex(oriented,n-4,n+1),null);
    }

    /** STR-075: existing-position stop update only, effective after the evaluated bar closes. */
    public enum StopStatus { HOLD,TIGHTEN,PREVIOUS_STOP_TOUCHED }
    public record PositionState(long instrumentId,String tradingSymbol,Direction direction,Instant entryAt,
            Instant previousStopAsOf,BigDecimal previousStop) {}
    public record StopUpdate(Pattern pattern,Direction direction,StopStatus status,BigDecimal stop,Instant effectiveAfter) {}
    public Optional<StopUpdate> trailingStop(ScanContext context,PositionState state) {
        var b=validated(context,16);if(b.isEmpty()||state==null||state.direction()==null
                ||state.instrumentId()!=context.instrumentId()||!context.tradingSymbol().equals(state.tradingSymbol())
                ||state.entryAt()==null||state.previousStop()==null||state.previousStop().signum()<=0) return Optional.empty();
        int n=b.size()-1;var latest=b.getLast();var effective=latest.candleTime().plus(BAR);
        if(!latest.candleTime().equals(state.previousStopAsOf())||state.entryAt().isAfter(latest.candleTime())) return Optional.empty();
        int start=-1;for(int i=1;i<=n;i++) if(b.get(i).candleTime().equals(state.entryAt())){start=i;break;}
        if(start<0) return Optional.empty();
        boolean longSide=state.direction()==Direction.LONG;BigDecimal previous=state.previousStop(),priorClose=b.get(n-1).close();
        if(longSide?previous.compareTo(priorClose)>=0:previous.compareTo(priorClose)<=0) return Optional.empty();
        boolean touched=longSide?latest.low().compareTo(previous)<=0:latest.high().compareTo(previous)>=0;
        if(touched) return Optional.of(new StopUpdate(Pattern.ATR_TRAILING_STOP,state.direction(),StopStatus.PREVIOUS_STOP_TOUCHED,previous,effective));
        double atr=SwingIndicators.atr(b,n,14);if(!Double.isFinite(atr)||atr<=0) return Optional.empty();
        BigDecimal extreme=longSide?b.get(start).high():b.get(start).low();
        for(int i=start+1;i<=n;i++) extreme=longSide?extreme.max(b.get(i).high()):extreme.min(b.get(i).low());
        BigDecimal offset=BigDecimal.valueOf(atr).multiply(BigDecimal.valueOf(3));
        BigDecimal proposed=(longSide?extreme.subtract(offset):extreme.add(offset)).setScale(2,longSide?RoundingMode.DOWN:RoundingMode.UP);
        boolean tighter=proposed.signum()>0&&(longSide?proposed.compareTo(previous)>0&&proposed.compareTo(latest.close())<0
                :proposed.compareTo(previous)<0&&proposed.compareTo(latest.close())>0);
        return Optional.of(new StopUpdate(Pattern.ATR_TRAILING_STOP,state.direction(),tighter?StopStatus.TIGHTEN:StopStatus.HOLD,tighter?proposed:previous,effective));
    }

    private static boolean validPrices(MarketCandle b) {
        return b.open()!=null && b.high()!=null && b.low()!=null && b.close()!=null
                && b.low().signum()>0 && b.high().compareTo(b.low())>=0
                && b.open().compareTo(b.low())>=0 && b.open().compareTo(b.high())<=0
                && b.close().compareTo(b.low())>=0 && b.close().compareTo(b.high())<=0
                && Double.isFinite(b.high().doubleValue()) && b.low().doubleValue()>0;
    }
}
