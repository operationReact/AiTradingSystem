package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Converts authoritative, finalized provider one-minute OHLCV events to a
 * contiguous five-minute research prefix. Do not feed sampled LTP ticks into
 * this class. A missing minute must be recovered from the authorized source.
 * The caller owns provider finality, session-calendar and source-use checks.
 */
public final class MindLiveBarAggregator {
    public record Listing(long instrumentId, String symbol, String token, UUID catalogueVersion) {
        public Listing {
            if (instrumentId < 1 || symbol == null || symbol.isBlank()
                    || token == null || token.isBlank() || catalogueVersion == null)
                throw new IllegalArgumentException("invalid listing");
        }
    }
    public record Minute(long instrumentId, Instant start, BigDecimal open,
            BigDecimal high, BigDecimal low, BigDecimal close, long volume,
            Instant receivedAt) {}
    public enum Result { BUFFERED, SUBMITTED, DUPLICATE, GAP, INVALID, BACKPRESSURE }
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final int MAX_MINUTES = 375;
    private final Map<Long, Listing> roster;
    private final MindLiveIntradayPipeline pipeline;
    private final String candleSource;
    private final Map<Long, State> states = new HashMap<>();
    private long missing, rejected;
    private static final class State {
        LocalDate date;
        final List<Minute> minutes = new ArrayList<>();
        final List<MarketCandle> bars = new ArrayList<>();
        boolean pending,recoveredPrefix;
    }

    public MindLiveBarAggregator(Map<Long, Listing> roster, MindLiveIntradayPipeline pipeline) {
        this(roster,pipeline,"UPSTOX_FINALIZED_MINUTE_AGGREGATE");
    }

    public MindLiveBarAggregator(Map<Long, Listing> roster,MindLiveIntradayPipeline pipeline,String candleSource) {
        if(candleSource==null||!candleSource.matches("[A-Z0-9_]{3,80}"))throw new IllegalArgumentException("invalid candle source");
        if (roster == null || roster.isEmpty() || roster.size() > 1500 || pipeline == null
                || roster.entrySet().stream().anyMatch(e -> e.getKey() == null
                    || e.getValue() == null || e.getKey() != e.getValue().instrumentId()))
            throw new IllegalArgumentException("invalid aggregator roster");
        this.roster = Map.copyOf(roster);
        this.pipeline = pipeline;
        this.candleSource=candleSource;
    }

    public synchronized Result accept(Minute m) {
        if (!valid(m)) { rejected++; return Result.INVALID; }
        var listing = roster.get(m.instrumentId());
        if (listing == null) { rejected++; return Result.INVALID; }
        LocalDate date = m.start().atZone(INDIA).toLocalDate();
        Instant open = date.atTime(9,15).atZone(INDIA).toInstant();
        State s = states.computeIfAbsent(m.instrumentId(), ignored -> new State());
        if (s.date != null && date.isBefore(s.date)) { rejected++; return Result.INVALID; }
        if (!date.equals(s.date)) {
            s.date = date; s.minutes.clear(); s.bars.clear(); s.pending = false; s.recoveredPrefix=false;
        }
        if (s.pending) {
            Result retry = submit(s, listing, m.receivedAt());
            if (retry != Result.SUBMITTED) return retry;
        }
        long index = java.time.Duration.between(open, m.start()).toMinutes();
        if (index < s.minutes.size()) {
            var old = s.minutes.get((int)index);
            if (!same(old,m)) { rejected++; return Result.INVALID; }
            return Result.DUPLICATE;
        }
        if (index != s.minutes.size()) { missing++; return Result.GAP; }
        s.minutes.add(m);
        if (s.minutes.size() % 5 != 0) return Result.BUFFERED;
        var five = s.minutes.subList(s.minutes.size()-5,s.minutes.size());
        BigDecimal high = five.getFirst().high(), low = five.getFirst().low();
        long volume = 0;
        try {
            for (var minute : five) {
                high = high.max(minute.high()); low = low.min(minute.low());
                volume = Math.addExact(volume,minute.volume());
            }
        } catch (ArithmeticException ex) {
            s.minutes.removeLast(); rejected++; return Result.INVALID;
        }
        if (volume <= 0) { s.minutes.removeLast(); rejected++; return Result.INVALID; }
        s.bars.add(new MarketCandle(0,listing.instrumentId(),"NSE",listing.symbol(),
                listing.token(),listing.catalogueVersion(),"FIVE_MINUTE",
                five.getFirst().start(),five.getFirst().open(),high,low,
                five.getLast().close(),volume,candleSource,m.receivedAt()));
        s.pending = true;
        return submit(s,listing,m.receivedAt());
    }

    private Result submit(State s, Listing listing, Instant now) {
        var context=new ScanContext(listing.instrumentId(),listing.symbol(),"NSE","FIVE_MINUTE",now,s.bars);
        var result = s.recoveredPrefix ? pipeline.resumeAfterRecovery(context) : pipeline.submit(context);
        return switch (result) {
            case ACCEPTED, DUPLICATE_OR_OLD -> { s.pending = false; s.recoveredPrefix=false; yield Result.SUBMITTED; }
            case OVERLOADED -> Result.BACKPRESSURE;
            case GAP -> { missing++; yield Result.GAP; }
            default -> { rejected++; yield Result.INVALID; }
        };
    }

    /** True only when the requested minute cannot extend the current contiguous prefix. */
    public synchronized boolean needsRecovery(long id,Instant minute) {
        if(!roster.containsKey(id)||minute==null)return false;
        var date=minute.atZone(INDIA).toLocalDate();
        long index=java.time.Duration.between(date.atTime(9,15).atZone(INDIA).toInstant(),minute).toMinutes();
        State s=states.get(id);
        return index>0&&(s==null||!date.equals(s.date)||index>s.minutes.size()
                ||(s.pending&&!s.bars.isEmpty()&&!minute.isBefore(s.bars.getLast().candleTime().plusSeconds(600))));
    }

    /** Atomically validate a complete authoritative session prefix, then resume
     * only at the latest fresh completed bar. Never replay missed live signals.
     */
    public synchronized Result recoverPrefix(long id,Instant through,List<Minute> supplied,Instant now){
        var listing=roster.get(id);
        if(listing==null||through==null||now==null||supplied==null||supplied.isEmpty()
                ||supplied.size()>MAX_MINUTES)return Result.INVALID;
        var date=through.atZone(INDIA).toLocalDate();
        var open=date.atTime(9,15).atZone(INDIA).toInstant();
        long expected=java.time.Duration.between(open,through).toMinutes()+1;
        if(expected!=supplied.size()||!through.equals(supplied.getLast().start())
                ||now.isBefore(through.plusSeconds(60)))return Result.GAP;
        State old=states.get(id), next=new State();next.date=date;next.recoveredPrefix=true;
        if(old!=null&&old.date!=null&&(!date.equals(old.date)&&date.isBefore(old.date)
                ||date.equals(old.date)&&old.minutes.size()>supplied.size()))return Result.INVALID;
        for(int i=0;i<supplied.size();i++){
            Minute m=supplied.get(i);
            if(!valid(m)||m.instrumentId()!=id||!open.plusSeconds(60L*i).equals(m.start())
                    ||m.receivedAt().isAfter(now))return Result.INVALID;
            if(old!=null&&date.equals(old.date)&&i<old.minutes.size()&&!same(old.minutes.get(i),m))
                return Result.INVALID;
            next.minutes.add(m);
            if(next.minutes.size()%5!=0)continue;
            var five=next.minutes.subList(i-4,i+1);
            BigDecimal high=five.getFirst().high(),low=five.getFirst().low();
            long volume=0;
            try{
                for(var row:five){high=high.max(row.high());low=low.min(row.low());volume=Math.addExact(volume,row.volume());}
            }catch(ArithmeticException ex){return Result.INVALID;}
            if(volume<=0)return Result.INVALID;
            next.bars.add(new MarketCandle(0,id,"NSE",listing.symbol(),listing.token(),listing.catalogueVersion(),
                "FIVE_MINUTE",five.getFirst().start(),five.getFirst().open(),high,low,
                five.getLast().close(),volume,candleSource,now));
        }
        states.put(id,next);
        if(next.bars.isEmpty())return Result.BUFFERED;
        var context=new ScanContext(id,listing.symbol(),"NSE","FIVE_MINUTE",now,next.bars);
        if(IntradayFinalEntryResearch.validated(context,1).isEmpty())return Result.BUFFERED;
        next.pending=true;
        return submit(next,listing,now);
    }

    public synchronized long gapEvents() { return missing; }
    public synchronized long invalidEvents() { return rejected; }

    private static boolean valid(Minute m) {
        if (m == null || m.start() == null || m.receivedAt() == null
                || m.receivedAt().isBefore(m.start().plusSeconds(60)) || m.start().getNano()!=0
                || m.start().getEpochSecond()%60!=0 || m.volume()<0
                || m.open()==null || m.high()==null || m.low()==null || m.close()==null
                || m.low().signum()<=0 || m.high().compareTo(m.low())<0
                || m.open().compareTo(m.low())<0 || m.open().compareTo(m.high())>0
                || m.close().compareTo(m.low())<0 || m.close().compareTo(m.high())>0) return false;
        var local = m.start().atZone(INDIA);
        long offset = java.time.Duration.between(local.toLocalDate().atTime(9,15),local.toLocalDateTime()).toMinutes();
        return offset>=0 && offset<MAX_MINUTES;
    }

    private static boolean same(Minute a, Minute b) {
        return a.open().compareTo(b.open())==0 && a.high().compareTo(b.high())==0
                && a.low().compareTo(b.low())==0 && a.close().compareTo(b.close())==0
                && a.volume()==b.volume();
    }
}
