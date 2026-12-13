package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.marketdata.RelianceContinuousSession;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Signal;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.ArrayList;

/**
 * Deterministic offline per-share replay for candle-only entries.
 * No live orders, portfolio compounding, fill guarantees or performance certification.
 * Caller must provide complete, corporate-action-consistent sessions and an expected calendar.
 * Source reference is a supplied label, not a proof of data custody.
 */
public final class IntradayDirectionalHistoricalReplay {
    private static final MathContext MC=MathContext.DECIMAL128;
    private static final BigDecimal BPS=new BigDecimal("10000");
    public static final LocalTime DEFAULT_SQUARE_OFF=LocalTime.of(15,15);
    public record Session(LocalDate date,List<MarketCandle> candles) {
        public Session{candles=List.copyOf(candles);}
    }
    public record Request(String strategyId,Direction direction,long instrumentId,String tradingSymbol,
            String sourceReference,List<LocalDate> expectedSessions,List<Session> sessions,
            BigDecimal feeBpsPerSide,BigDecimal slippageBpsPerSide,LocalTime squareOffTime) {
        public Request(String strategyId,Direction direction,long instrumentId,String tradingSymbol,
                String sourceReference,List<LocalDate> expectedSessions,List<Session> sessions,
                BigDecimal feeBpsPerSide,BigDecimal slippageBpsPerSide){
            this(strategyId,direction,instrumentId,tradingSymbol,sourceReference,expectedSessions,sessions,
                    feeBpsPerSide,slippageBpsPerSide,DEFAULT_SQUARE_OFF);
        }
        public Request{expectedSessions=List.copyOf(expectedSessions);sessions=List.copyOf(sessions);}
    }
    public enum Status{COMPLETE,INVALID_REQUEST,INVALID_SESSION,UNSUPPORTED_RULE,EVALUATOR_ERROR}
    public enum ExitReason{STOP_GAP,STOP,TARGET,SESSION_CLOSE,AUTO_SQUARE_OFF}
    public record Trade(LocalDate session,Instant signalAt,Instant entryBar,Instant exitBar,Direction direction,
            BigDecimal entryPrice,BigDecimal exitPrice,BigDecimal stop,BigDecimal target,
            ExitReason exitReason,BigDecimal grossPnl,BigDecimal fees,BigDecimal netPnl){}
    public record Result(Status status,int sessions,int signals,int skippedEntries,List<Trade> trades,
            BigDecimal grossPnl,BigDecimal fees,BigDecimal netPnl) {
        public Result{trades=List.copyOf(trades);}
    }
    private record Position(Signal signal,Instant entryBar,BigDecimal entryPrice){}
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    public Result replay(Request r){
        if(r==null||r.direction()==null||r.instrumentId()<1||r.tradingSymbol()==null||r.tradingSymbol().isBlank()
                ||r.sourceReference()==null||r.sourceReference().isBlank()||r.expectedSessions().isEmpty()
                ||r.expectedSessions().size()>5000||r.expectedSessions().size()!=r.sessions().size()
                ||!validSquareOff(r.squareOffTime())||!validBps(r.feeBpsPerSide())||!validBps(r.slippageBpsPerSide()))return rejected(Status.INVALID_REQUEST);
        boolean supported=scanner.definitions().stream().anyMatch(d->d.strategyId().equals(r.strategyId())&&d.directions().contains(r.direction()));
        if(!supported)return rejected(Status.UNSUPPORTED_RULE);
        LocalDate previous=null;
        for(int k=0;k<r.sessions().size();k++){
            var s=r.sessions().get(k);
            if(s.date()==null||!s.date().equals(r.expectedSessions().get(k))||(previous!=null&&!s.date().isAfter(previous))
                    ||!validSession(r,s))return rejected(Status.INVALID_SESSION);
            previous=s.date();
        }
        var trades=new ArrayList<Trade>();int signals=0,skipped=0;
        for(var session:r.sessions()){
            var b=session.candles();Position held=null;
            LocalTime squareOff=r.squareOffTime();
            if (privateReliance(r)) {
                // If continuous trading closes at the usual cutoff, flatten at the
                // last tradable bar's observed open, before the auction.
                var lastOpen=b.getLast().candleTime().atZone(IntradayFinalEntryResearch.INDIA).toLocalTime();
                if (lastOpen.isBefore(squareOff)) squareOff=lastOpen;
            }
            for(int i=1;i<b.size();i++){
                var bar=b.get(i);
                // Match the legacy default square-off boundary: flatten at its observed open,
                // before reading that bar\u2019s high/low/close or generating any further entry.
                if(!bar.candleTime().atZone(IntradayFinalEntryResearch.INDIA).toLocalTime().isBefore(squareOff)){
                    if(held!=null){trades.add(close(r,session.date(),held,bar.candleTime(),bar.open(),ExitReason.AUTO_SQUARE_OFF));held=null;}
                    break;
                }
                // At bar open, only the preceding completed bars can contribute to the decision.
                if(held==null){
                    var context=new ScanContext(r.instrumentId(),r.tradingSymbol(),"NSE","FIVE_MINUTE",bar.candleTime(),b.subList(0,i));
                    var reading=scanner.evaluate(r.strategyId(),r.direction(),context);
                    if(reading.status()==IntradayDirectionalResearchScanner.Status.EVALUATOR_ERROR
                            ||reading.status()==IntradayDirectionalResearchScanner.Status.INVALID_CONTEXT)
                        return rejected(Status.EVALUATOR_ERROR);
                    if(reading.signal().isPresent()){
                        signals++;
                        var s=reading.signal().orElseThrow();
                        BigDecimal entry=slip(bar.open(),r.direction()==Direction.LONG,r.slippageBpsPerSide());
                        if(!inside(bar.open(),s)||!inside(entry,s))skipped++;
                        else held=new Position(s,bar.candleTime(),entry);
                    }
                }
                if(held!=null){
                    var s=held.signal();boolean l=r.direction()==Direction.LONG;
                    ExitReason reason=null;BigDecimal raw=null;
                    // Opening gaps are resolved first; an ambiguous intrabar stop/target touch is adverse-first.
                    if(l?bar.open().compareTo(s.invalidationPrice())<=0:bar.open().compareTo(s.invalidationPrice())>=0){
                        reason=ExitReason.STOP_GAP;raw=bar.open();
                    }else if(l?bar.open().compareTo(s.hypotheticalTarget())>=0:bar.open().compareTo(s.hypotheticalTarget())<=0){
                        reason=ExitReason.TARGET;raw=s.hypotheticalTarget(); // no favourable gap improvement
                    }else if(l?bar.low().compareTo(s.invalidationPrice())<=0:bar.high().compareTo(s.invalidationPrice())>=0){
                        reason=ExitReason.STOP;raw=s.invalidationPrice();
                    }else if(l?bar.high().compareTo(s.hypotheticalTarget())>=0:bar.low().compareTo(s.hypotheticalTarget())<=0){
                        reason=ExitReason.TARGET;raw=s.hypotheticalTarget();
                    }else if(i==b.size()-1){reason=ExitReason.SESSION_CLOSE;raw=bar.close();}
                    if(reason!=null){trades.add(close(r,session.date(),held,bar.candleTime(),raw,reason));held=null;}
                }
            }
            if(held!=null)throw new IllegalStateException("overnight carry forbidden");
        }
        BigDecimal gross=BigDecimal.ZERO,fees=BigDecimal.ZERO,net=BigDecimal.ZERO;
        for(var t:trades){gross=gross.add(t.grossPnl());fees=fees.add(t.fees());net=net.add(t.netPnl());}
        return new Result(Status.COMPLETE,r.sessions().size(),signals,skipped,trades,gross,fees,net);
    }
    private static boolean validSession(Request r,Session s){
        int barCount=privateReliance(r) ? RelianceContinuousSession.fiveMinuteBars(s.date()) : 75;
        if(s.candles().size()!=barCount)return false;
        Instant open=s.date().atTime(LocalTime.of(9,15)).atZone(IntradayFinalEntryResearch.INDIA).toInstant();
        for(int i=0;i<barCount;i++){
            var c=s.candles().get(i);
            if(c.instrumentId()!=r.instrumentId()||!r.tradingSymbol().equals(c.tradingSymbol())||!"NSE".equals(c.exchange())
                    ||!"FIVE_MINUTE".equals(c.interval())||!open.plusSeconds(i*300L).equals(c.candleTime())
                    ||c.volume()<=0||!positive(c.open())||!positive(c.high())||!positive(c.low())||!positive(c.close())
                    ||c.high().compareTo(c.low())<0||c.open().compareTo(c.high())>0||c.open().compareTo(c.low())<0
                    ||c.close().compareTo(c.high())>0||c.close().compareTo(c.low())<0)return false;
        }
        return true;
    }
    private static boolean privateReliance(Request r) {
        return "UPSTOX_OWNER_PRIVATE".equals(r.sourceReference()) && "RELIANCE-EQ".equals(r.tradingSymbol());
    }

    private static boolean positive(BigDecimal n){return n!=null&&n.signum()>0&&Double.isFinite(n.doubleValue());}
    private static boolean validSquareOff(LocalTime t){
        return t!=null&&t.isAfter(LocalTime.of(9,15))&&!t.isAfter(DEFAULT_SQUARE_OFF)
                &&t.getSecond()==0&&t.getNano()==0&&t.getMinute()%5==0;
    }
    private static boolean validBps(BigDecimal n){return n!=null&&n.signum()>=0&&n.compareTo(new BigDecimal("1000"))<=0;}
    private static BigDecimal slip(BigDecimal price,boolean buy,BigDecimal bps){
        BigDecimal f=bps.divide(BPS,MC);
        return price.multiply(buy?BigDecimal.ONE.add(f):BigDecimal.ONE.subtract(f),MC);
    }
    private static boolean inside(BigDecimal price,Signal s){
        return s.direction()==Direction.LONG?price.compareTo(s.invalidationPrice())>0&&price.compareTo(s.hypotheticalTarget())<0
                :price.compareTo(s.invalidationPrice())<0&&price.compareTo(s.hypotheticalTarget())>0;
    }
    private static Trade close(Request r,LocalDate date,Position held,Instant bar,BigDecimal raw,ExitReason reason){
        boolean l=r.direction()==Direction.LONG;
        BigDecimal exit=slip(raw,!l,r.slippageBpsPerSide());
        BigDecimal gross=l?exit.subtract(held.entryPrice()):held.entryPrice().subtract(exit);
        BigDecimal fees=held.entryPrice().add(exit).multiply(r.feeBpsPerSide(),MC).divide(BPS,MC);
        return new Trade(date,held.signal().evaluatedAt(),held.entryBar(),bar,r.direction(),held.entryPrice(),exit,
                held.signal().invalidationPrice(),held.signal().hypotheticalTarget(),reason,gross,fees,gross.subtract(fees));
    }
    private static Result rejected(Status s){return new Result(s,0,0,0,List.of(),BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);}
}
