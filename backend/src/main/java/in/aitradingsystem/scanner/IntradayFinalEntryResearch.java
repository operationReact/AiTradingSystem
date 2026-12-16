package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Final proposed intraday research batch: exact SMA-cross variant and eight short-side rules.
 * All signals are typed, hypothetical and intentionally outside the legacy scanner.
 * Daily and borrow inputs must be supplied by trusted point-in-time upstream sources.
 */
public final class IntradayFinalEntryResearch {
    static final ZoneId INDIA=ZoneId.of("Asia/Kolkata");
    static final Duration BAR=Duration.ofMinutes(5);
    public enum Direction { LONG, SHORT }
    public enum Rule {
        SMA_CROSS("STR-001",21), TREND_SHORT("STR-213",21),
        BEARISH_BREAKDOWN("STR-214",22), FAILED_BREAKOUT_SHORT("STR-215",12),
        VWAP_REJECTION_SHORT("STR-216",12), BEARISH_MOMENTUM_SHORT("STR-217",17),
        GAP_DOWN_CONTINUATION("STR-218",4), OVERBOUGHT_SHORT_REVERSION("STR-219",21),
        BORROW_ELIGIBLE_SHORT("STR-220",22);
        private final String id;
        private final int minimum;
        Rule(String id,int minimum){this.id=id;this.minimum=minimum;}
        public String strategyId(){return id;}
        public int minimumCandles(){return minimum;}
    }
    public record Observation(Rule rule,Direction direction,long instrumentId,String tradingSymbol,
            Instant candleTime,BigDecimal referencePrice,BigDecimal invalidationPrice,
            BigDecimal hypotheticalTarget,List<String> reasons){
        public Observation{reasons=List.copyOf(reasons);}
    }
    public record BorrowEvidence(long instrumentId,String tradingSymbol,String exchange,
            Instant observedAt,Instant validUntil,long availableQuantity,boolean eligible,
            String sourceReference) {}

    public Optional<Observation> evaluate(Rule rule,Direction direction,ScanContext context){
        if(rule==null||direction==null||(rule!=Rule.SMA_CROSS&&direction!=Direction.SHORT))return Optional.empty();
        var b=validated(context,rule.minimumCandles());
        if(b.isEmpty())return Optional.empty();
        int n=b.size()-1;
        boolean signal=switch(rule){
            case SMA_CROSS -> smaCross(b,n,direction);
            case TREND_SHORT -> trendShort(b,n);
            case BEARISH_BREAKDOWN -> breakdown(b,n);
            case FAILED_BREAKOUT_SHORT -> failedBreakout(b,n);
            case VWAP_REJECTION_SHORT -> vwapReject(b,n);
            case BEARISH_MOMENTUM_SHORT -> momentum(b,n);
            case OVERBOUGHT_SHORT_REVERSION -> overbought(b,n);
            case GAP_DOWN_CONTINUATION,BORROW_ELIGIBLE_SHORT -> false;
        };
        if(!signal)return Optional.empty();
        int start=switch(rule){case FAILED_BREAKOUT_SHORT,VWAP_REJECTION_SHORT -> n-1;default -> n-4;};
        return observation(rule,direction,context,b,start);
    }

    private static boolean smaCross(List<MarketCandle>b,int n,Direction d){
        double p=SwingIndicators.sma(b,n-1,5)-SwingIndicators.sma(b,n-1,20);
        double s=SwingIndicators.sma(b,n,5)-SwingIndicators.sma(b,n,20);
        return Double.isFinite(p)&&Double.isFinite(s)&&(d==Direction.LONG?
                p<=0&&s>0&&bull(b.get(n)):p>=0&&s<0&&bear(b.get(n)));
    }
    private static boolean trendShort(List<MarketCandle>b,int n){
        double f=SwingIndicators.ema(b,n,10),slow=SwingIndicators.ema(b,n,20);
        double prior=SwingIndicators.ema(b,n-1,10);
        return Double.isFinite(f)&&Double.isFinite(slow)&&f<slow&&f<prior
                &&b.get(n-1).close().doubleValue()>=prior&&b.get(n).close().doubleValue()<f&&bear(b.get(n));
    }
    private static boolean breakdown(List<MarketCandle>b,int n){
        var x=b.get(n);
        return bear(x)&&x.close().compareTo(low(b,n-20,n))<0
                &&b.get(n-1).close().compareTo(low(b,n-21,n-1))>=0&&volumeAtLeast(b,n,10,"1.5");
    }
    private static boolean failedBreakout(List<MarketCandle>b,int n){
        BigDecimal ceiling=high(b,n-11,n-1);
        var p=b.get(n-1);var x=b.get(n);
        return p.high().compareTo(ceiling)>0&&p.close().compareTo(ceiling)<0
                &&p.high().subtract(p.open().max(p.close())).multiply(BigDecimal.TWO).compareTo(p.high().subtract(p.low()))>=0
                &&bear(x)&&x.close().compareTo(p.low())<0&&x.high().compareTo(p.high())<0;
    }
    private static BigDecimal vwap(List<MarketCandle>b,int end){
        BigDecimal weighted=BigDecimal.ZERO,volume=BigDecimal.ZERO;
        for(int i=0;i<=end;i++){var x=b.get(i);var v=BigDecimal.valueOf(x.volume());
            weighted=weighted.add(x.high().add(x.low()).add(x.close()).multiply(v));volume=volume.add(v);}
        return weighted.divide(volume.multiply(BigDecimal.valueOf(3)),12,RoundingMode.HALF_UP);
    }
    private static boolean vwapReject(List<MarketCandle>b,int n){
        var p=b.get(n-1);var x=b.get(n);var pv=vwap(b,n-1);var cv=vwap(b,n);
        return p.close().compareTo(pv)<0&&p.high().compareTo(pv)>=0&&cv.compareTo(pv)<=0
                &&bear(x)&&x.close().compareTo(p.low())<0&&x.close().compareTo(cv)<0
                &&x.high().compareTo(p.high())<0&&volumeAtLeast(b,n,5,"1");
    }
    private static boolean momentum(List<MarketCandle>b,int n){
        var pair=SwingIndicators.rsiPair(b,n,14);
        double p=pair.previous(),r=pair.current();
        return Double.isFinite(p)&&Double.isFinite(r)&&p>=40&&r<40&&r>=20
                &&bear(b.get(n))&&b.get(n).close().compareTo(b.get(n-5).close().multiply(new BigDecimal("0.99")))<=0;
    }
    private static boolean overbought(List<MarketCandle>b,int n){
        var pair=SwingIndicators.rsiPair(b,n,14);
        double p=pair.previous(),r=pair.current();
        return Double.isFinite(p)&&Double.isFinite(r)&&p>=80&&r<80&&r>=50
                &&bear(b.get(n))&&b.get(n).close().doubleValue()>SwingIndicators.sma(b,n,20)
                &&b.get(n).close().compareTo(b.get(n-1).low())<0;
    }
    public Optional<Observation> gapDown(ScanContext context,LocalDate expectedPriorSession,MarketCandle prior){
        var b=validated(context,4);if(b.isEmpty()||!validPrior(context,b,expectedPriorSession,prior))return Optional.empty();
        int n=b.size()-1;var x=b.get(n);BigDecimal previous=prior.close(),gap=previous.subtract(b.getFirst().open());
        if(gap.compareTo(previous.multiply(new BigDecimal("0.01")))<0||gap.compareTo(previous.multiply(new BigDecimal("0.05")))>0
                ||n>=12||!bear(x)||x.close().compareTo(low(b,0,3))>=0)return Optional.empty();
        for(int i=0;i<=n;i++)if(b.get(i).high().compareTo(previous)>=0||(i>=3&&i<n&&b.get(i).close().compareTo(low(b,0,3))<0))return Optional.empty();
        return observation(Rule.GAP_DOWN_CONTINUATION,Direction.SHORT,context,b,0);
    }
    public Optional<Observation> borrowEligibleShort(ScanContext context,BorrowEvidence evidence,long requestedQuantity){
        var b=validated(context,22);
        if(b.isEmpty()||evidence==null||requestedQuantity<=0||!evidence.eligible()||evidence.availableQuantity()<requestedQuantity
                ||evidence.instrumentId()!=context.instrumentId()||!context.tradingSymbol().equals(evidence.tradingSymbol())
                ||!context.exchange().equals(evidence.exchange())||evidence.observedAt()==null||evidence.validUntil()==null
                ||evidence.observedAt().isAfter(context.evaluatedAt())||evidence.observedAt().isBefore(context.evaluatedAt().minus(Duration.ofMinutes(5)))
                ||!evidence.validUntil().isAfter(context.evaluatedAt())||evidence.sourceReference()==null||evidence.sourceReference().isBlank())
            return Optional.empty();
        if(!breakdown(b,b.size()-1))return Optional.empty();
        // Eligibility snapshot is not a locate, loan, overnight authorization or order permission.
        return observation(Rule.BORROW_ELIGIBLE_SHORT,Direction.SHORT,context,b,b.size()-5);
    }
    private static Optional<Observation> observation(Rule rule,Direction d,ScanContext ctx,List<MarketCandle>b,int start){
        var last=b.getLast();boolean l=d==Direction.LONG;
        BigDecimal stop=(l?low(b,start,b.size()):high(b,start,b.size())).setScale(2,l?RoundingMode.DOWN:RoundingMode.UP);
        BigDecimal entry=last.close(),risk=l?entry.subtract(stop):stop.subtract(entry);
        if(stop.signum()<=0||risk.signum()<=0)return Optional.empty();
        BigDecimal target=(l?entry.add(risk.multiply(BigDecimal.TWO)):entry.subtract(risk.multiply(BigDecimal.TWO))).setScale(2,RoundingMode.HALF_UP);
        if(target.signum()<=0||(l?target.compareTo(entry)<=0:target.compareTo(entry)>=0))return Optional.empty();
        return Optional.of(new Observation(rule,d,ctx.instrumentId(),ctx.tradingSymbol(),last.candleTime(),entry,stop,target,
                List.of(rule.strategyId(),rule.name(),"COMPLETE_SESSION_PREFIX","DIRECTION_EXPLICIT","RESEARCH_ONLY")));
    }
    static boolean validPrior(ScanContext ctx,List<MarketCandle>b,LocalDate day,MarketCandle p){
        LocalDate date=b.getFirst().candleTime().atZone(INDIA).toLocalDate();
        return day!=null&&p!=null&&day.isBefore(date)&&!day.isBefore(date.minusDays(7))
                &&p.candleTime()!=null&&p.candleTime().atZone(INDIA).toLocalDate().equals(day)
                &&p.instrumentId()==ctx.instrumentId()&&ctx.tradingSymbol().equals(p.tradingSymbol())
                &&ctx.exchange().equals(p.exchange())&&"ONE_DAY".equals(p.interval())&&p.volume()>0&&validPrices(p);
    }
    static BigDecimal low(List<MarketCandle>b,int from,int to){BigDecimal x=b.get(from).low();for(int i=from+1;i<to;i++)x=x.min(b.get(i).low());return x;}
    static BigDecimal high(List<MarketCandle>b,int from,int to){BigDecimal x=b.get(from).high();for(int i=from+1;i<to;i++)x=x.max(b.get(i).high());return x;}
    static BigDecimal volumeSum(List<MarketCandle>b,int from,int to){BigDecimal x=BigDecimal.ZERO;for(int i=from;i<to;i++)x=x.add(BigDecimal.valueOf(b.get(i).volume()));return x;}
    private static boolean volumeAtLeast(List<MarketCandle>b,int n,int count,String multiple){
        return BigDecimal.valueOf(b.get(n).volume()).multiply(BigDecimal.valueOf(count)).compareTo(volumeSum(b,n-count,n).multiply(new BigDecimal(multiple)))>=0;
    }
    private static boolean bull(MarketCandle b){return b.close().compareTo(b.open())>0;}
    private static boolean bear(MarketCandle b){return b.close().compareTo(b.open())<0;}

    static List<MarketCandle> validated(ScanContext context,int minimum) {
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


    private static boolean validPrices(MarketCandle b) {
        return b.open()!=null && b.high()!=null && b.low()!=null && b.close()!=null
                && b.low().signum()>0 && b.high().compareTo(b.low())>=0
                && b.open().compareTo(b.low())>=0 && b.open().compareTo(b.high())<=0
                && b.close().compareTo(b.low())>=0 && b.close().compareTo(b.high())<=0
                && Double.isFinite(b.high().doubleValue()) && b.low().doubleValue()>0;
    }

}
