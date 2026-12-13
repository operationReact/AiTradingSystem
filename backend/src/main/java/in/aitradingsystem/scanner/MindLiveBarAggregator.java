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
    private final Map<Long, State> states = new HashMap<>();
    private long missing, rejected;
    private static final class State {
        LocalDate date;
        final List<Minute> minutes = new ArrayList<>();
        final List<MarketCandle> bars = new ArrayList<>();
        boolean pending;
    }

    public MindLiveBarAggregator(Map<Long, Listing> roster, MindLiveIntradayPipeline pipeline) {
        if (roster == null || roster.isEmpty() || roster.size() > 1500 || pipeline == null
                || roster.entrySet().stream().anyMatch(e -> e.getKey() == null
                    || e.getValue() == null || e.getKey() != e.getValue().instrumentId()))
            throw new IllegalArgumentException("invalid aggregator roster");
        this.roster = Map.copyOf(roster);
        this.pipeline = pipeline;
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
            s.date = date; s.minutes.clear(); s.bars.clear(); s.pending = false;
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
                five.getLast().close(),volume,"UPSTOX_FINALIZED_MINUTE_AGGREGATE",m.receivedAt()));
        s.pending = true;
        return submit(s,listing,m.receivedAt());
    }

    private Result submit(State s, Listing listing, Instant now) {
        var result = pipeline.submit(new ScanContext(listing.instrumentId(),listing.symbol(),"NSE",
                "FIVE_MINUTE",now,s.bars));
        return switch (result) {
            case ACCEPTED, DUPLICATE_OR_OLD -> { s.pending = false; yield Result.SUBMITTED; }
            case OVERLOADED -> Result.BACKPRESSURE;
            case GAP -> { missing++; yield Result.GAP; }
            default -> { rejected++; yield Result.INVALID; }
        };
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
