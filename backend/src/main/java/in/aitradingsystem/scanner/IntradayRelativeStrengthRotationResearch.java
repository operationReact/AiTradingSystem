package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * STR-014: fresh entry into the top quartile of a fixed, synchronized research universe
 * by 12-bar return. Universe membership is supplied explicitly, not inferred from available data.
 * No scanner registration: the single-instrument ScannerStrategy contract cannot express rotation.
 */
public final class IntradayRelativeStrengthRotationResearch {
    public static final String NAME = "INTRADAY_RELATIVE_STRENGTH_ROTATION_RESEARCH_V1";
    private static final int LOOKBACK = 12;
    private static final int MIN_BARS = LOOKBACK + 2;
    private static final int MIN_UNIVERSE = 4;
    private static final int MAX_UNIVERSE = 100;
    private static final Duration BAR = Duration.ofMinutes(5);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    public List<ScanCandidate> evaluate(Set<Long> expectedUniverse, List<ScanContext> contexts) {
        if (expectedUniverse == null || contexts == null || expectedUniverse.size() < MIN_UNIVERSE
                || expectedUniverse.size() > MAX_UNIVERSE || contexts.size() != expectedUniverse.size())
            return List.of();
        Set<Long> seen = new HashSet<>();
        Set<String> symbols = new HashSet<>();
        List<Observation> observations = new ArrayList<>();
        Instant cutoff = null;
        Instant evaluatedAt = null;
        for (ScanContext context : contexts) {
            if (context == null || !expectedUniverse.contains(context.instrumentId())
                    || !seen.add(context.instrumentId()) || !symbols.add(context.tradingSymbol())) return List.of();
            List<MarketCandle> bars = sessionBars(context);
            if (bars.isEmpty()) return List.of();
            MarketCandle latest = bars.getLast();
            if (cutoff == null) {
                cutoff = latest.candleTime();
                evaluatedAt = context.evaluatedAt();
            } else if (!cutoff.equals(latest.candleTime()) || !evaluatedAt.equals(context.evaluatedAt())) {
                return List.of();
            }
            int last = bars.size() - 1;
            observations.add(new Observation(context, bars, ratio(bars, last), ratio(bars, last - 1)));
        }
        int slots = (observations.size() + 3) / 4;
        List<ScanCandidate> result = new ArrayList<>();
        for (Observation o : observations) {
            // Worst rank among tied returns: abstain on ambiguous ties at the boundary.
            long currentRank = observations.stream().filter(p -> p.current().compareTo(o.current()) >= 0).count();
            long previousRank = observations.stream().filter(p -> p.previous().compareTo(o.previous()) >= 0).count();
            if (currentRank > slots || previousRank <= slots || o.current().numerator().compareTo(o.current().denominator()) <= 0)
                continue;
            MarketCandle latest = o.bars().getLast();
            BigDecimal stop = IndicatorMath.lowestLow(o.bars(), o.bars().size() - 5, o.bars().size())
                    .setScale(2, RoundingMode.DOWN);
            BigDecimal risk = latest.close().subtract(stop);
            if (stop.signum() <= 0 || risk.signum() <= 0) continue;
            BigDecimal target = latest.close().add(risk.multiply(BigDecimal.TWO)).setScale(2, RoundingMode.HALF_UP);
            if (target.compareTo(latest.close()) <= 0) continue;
            var c = o.context();
            result.add(new ScanCandidate(c.instrumentId(), c.tradingSymbol(), c.exchange(), c.interval(),
                    NAME, 0.60, latest.close(), stop, target, latest.candleTime(),
                    List.of("FRESH_TOP_QUARTILE_ENTRY", "POSITIVE_12_BAR_RETURN",
                            "SYNCHRONIZED_FIXED_UNIVERSE", "RESEARCH_CANDIDATE_ONLY")));
        }
        result.sort(Comparator.comparingLong(ScanCandidate::instrumentId));
        return List.copyOf(result);
    }

    private static Ratio ratio(List<MarketCandle> bars, int index) {
        return new Ratio(bars.get(index).close(), bars.get(index - LOOKBACK).close());
    }

    /** Exact rational comparison; price normalization without rounding or double overflow. */
    private record Ratio(BigDecimal numerator, BigDecimal denominator) implements Comparable<Ratio> {
        @Override public int compareTo(Ratio other) {
            return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
        }
    }

    private record Observation(ScanContext context, List<MarketCandle> bars, Ratio current, Ratio previous) {}

    private static List<MarketCandle> sessionBars(ScanContext c) {
        if (!"NSE".equals(c.exchange()) || !"FIVE_MINUTE".equals(c.interval()) || c.candles().isEmpty())
            return List.of();
        var latest = c.candles().getLast();
        var date = latest.candleTime().atZone(INDIA).toLocalDate();
        var bars = c.candles().stream().filter(b -> b.candleTime().atZone(INDIA).toLocalDate().equals(date)).toList();
        var open = date.atTime(LocalTime.of(9, 15)).atZone(INDIA).toInstant();
        var close = date.atTime(LocalTime.of(15, 30)).atZone(INDIA).toInstant();
        if (bars.size() < MIN_BARS || bars.size() > 75
                || c.evaluatedAt().isBefore(latest.candleTime().plus(BAR))
                || !c.evaluatedAt().isBefore(latest.candleTime().plus(BAR.multipliedBy(2)))
                || !c.evaluatedAt().isBefore(close)) return List.of();
        for (int i = 0; i < bars.size(); i++) {
            var b = bars.get(i);
            if (b.instrumentId() != c.instrumentId() || !c.tradingSymbol().equals(b.tradingSymbol())
                    || !c.exchange().equals(b.exchange()) || !c.interval().equals(b.interval())
                    || !open.plus(BAR.multipliedBy(i)).equals(b.candleTime()) || b.volume() <= 0
                    || b.open() == null || b.high() == null || b.low() == null || b.close() == null
                    || b.low().signum() <= 0 || b.high().compareTo(b.low()) < 0
                    || b.open().compareTo(b.low()) < 0 || b.open().compareTo(b.high()) > 0
                    || b.close().compareTo(b.low()) < 0 || b.close().compareTo(b.high()) > 0)
                return List.of();
        }
        return bars;
    }
}
