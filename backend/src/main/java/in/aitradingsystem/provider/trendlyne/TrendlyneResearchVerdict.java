package in.aitradingsystem.provider.trendlyne;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Deterministic, explainable effect of Trendlyne research evidence on a Mind decision.
 * Pure: no network or persistence. The effect can rank, flag or (when an operator
 * enables filtering) block a candidate; it can never create or place an order.
 * Trading prices always come from exchange-timestamped broker quotes, never from here.
 */
public final class TrendlyneResearchVerdict {
    private TrendlyneResearchVerdict() {}

    public enum Horizon { INTRADAY, SWING, POSITIONAL, MULTIBAGGER }
    public enum Effect { SUPPORTS, NEUTRAL, CAUTION, MISSING }
    public record Verdict(Horizon horizon, Effect effect, List<String> reasons, List<String> missing,
                          LocalDate providerAsOf, Long ageDays) {}

    /** Older evidence is treated as missing rather than silently trusted. Fundamentals used for
     * multibagger research change slowly, so that horizon tolerates a longer refresh cycle. */
    static final int MAX_AGE_DAYS = 5;
    static final int MULTIBAGGER_MAX_AGE_DAYS = 15;
    /** Multibagger research is limited to micro and nano caps (market cap in INR crore). */
    public static final java.math.BigDecimal MULTIBAGGER_MAX_MCAP_CR = new java.math.BigDecimal("5000");
    public static final java.math.BigDecimal NANO_MAX_MCAP_CR = new java.math.BigDecimal("500");

    public static String sizeClass(BigDecimal mcapCr) {
        if (mcapCr == null) return "UNKNOWN";
        if (mcapCr.compareTo(NANO_MAX_MCAP_CR) < 0) return "NANO";
        if (mcapCr.compareTo(MULTIBAGGER_MAX_MCAP_CR) <= 0) return "MICRO";
        if (mcapCr.compareTo(new BigDecimal("30000")) <= 0) return "SMALL";
        if (mcapCr.compareTo(new BigDecimal("100000")) <= 0) return "MID";
        return "LARGE";
    }

    static final Map<Horizon, List<String>> REQUIRED = Map.of(
        Horizon.INTRADAY, List.of("absscore", "rsi", "tldurabilitymetric"),
        Horizon.SWING, List.of("tldurabilitymetric", "absscore", "debtcea", "rsi"),
        Horizon.POSITIONAL, List.of("tldurabilitymetric", "tlvaluationmetric", "pitroskif", "debtcea"),
        Horizon.MULTIBAGGER, List.of("mcapq", "roeaave3", "debtcea", "pitroskif", "rev3a", "ni3a"));

    public static Verdict evaluate(Horizon horizon, Map<String, BigDecimal> metrics, LocalDate providerAsOf,
                                   LocalDate today) {
        var required = REQUIRED.get(horizon);
        var missing = new ArrayList<String>();
        for (String m : required) if (metrics == null || metrics.get(m) == null) missing.add(m);
        Long age = providerAsOf == null || today == null ? null : ChronoUnit.DAYS.between(providerAsOf, today);
        if (metrics == null || metrics.isEmpty() || providerAsOf == null)
            return new Verdict(horizon, Effect.MISSING, List.of("No Trendlyne evidence stored"), missing, null, null);
        if (age == null || age < 0)
            return new Verdict(horizon, Effect.MISSING, List.of("Trendlyne evidence date not verified"), missing, providerAsOf, age);
        int maxAge = horizon == Horizon.MULTIBAGGER ? MULTIBAGGER_MAX_AGE_DAYS : MAX_AGE_DAYS;
        if (age > maxAge)
            return new Verdict(horizon, Effect.MISSING, List.of("Trendlyne evidence is " + age + " days old"),
                missing, providerAsOf, age);
        BigDecimal capCr = metrics.get("mcapq");
        if (horizon == Horizon.MULTIBAGGER && capCr != null && capCr.compareTo(MULTIBAGGER_MAX_MCAP_CR) > 0)
            return new Verdict(horizon, Effect.CAUTION, List.of("Not a multibagger candidate: market cap ₹"
                + fmt(capCr.setScale(0, java.math.RoundingMode.HALF_UP)) + " Cr is above ₹5,000 Cr ("
                + sizeClass(capCr).toLowerCase() + " cap)"), missing, providerAsOf, age);
        // Young companies (often SME listings) have no 3-year history yet: judge them on what exists.
        boolean growthGap = horizon == Horizon.MULTIBAGGER && !missing.isEmpty()
            && missing.stream().allMatch(x -> x.equals("rev3a") || x.equals("ni3a"));
        boolean shortHistory = growthGap && metrics.get("rev1a") != null;
        boolean noGrowthData = growthGap && metrics.get("rev1a") == null;
        if ((horizon == Horizon.MULTIBAGGER && !missing.isEmpty() && !growthGap) || missing.size() * 2 > required.size())
            return new Verdict(horizon, Effect.MISSING, List.of("Too few Trendlyne metrics"), missing, providerAsOf, age);
        var caution = new ArrayList<String>();
        var support = new ArrayList<String>();
        var neutral = new ArrayList<String>();
        BigDecimal dur = metrics.get("tldurabilitymetric"), mom = metrics.get("absscore"),
            val = metrics.get("tlvaluationmetric"), rsi = metrics.get("rsi"), debt = metrics.get("debtcea"),
            pio = metrics.get("pitroskif"), roe3 = metrics.get("roeaave3"), mcap = metrics.get("mcapq"),
            rev3 = metrics.get("rev3a"), ni3 = metrics.get("ni3a");
        switch (horizon) {
            case INTRADAY -> {
                if (lt(mom, 35)) caution.add("Weak momentum score " + fmt(mom));
                if (gt(rsi, 75)) caution.add("RSI overbought " + fmt(rsi));
                if (lt(dur, 25)) caution.add("Very low durability " + fmt(dur));
                if (ge(mom, 55) && ge(dur, 55)) support.add("Momentum " + fmt(mom) + " and durability " + fmt(dur));
            }
            case SWING -> {
                if (lt(dur, 35)) caution.add("Low durability " + fmt(dur));
                if (lt(mom, 35)) caution.add("Weak momentum score " + fmt(mom));
                if (gt(debt, 2)) caution.add("High debt/equity " + fmt(debt));
                if (gt(rsi, 80)) caution.add("RSI overbought " + fmt(rsi));
                if (ge(dur, 55) && ge(mom, 50)) support.add("Durability " + fmt(dur) + ", momentum " + fmt(mom));
            }
            case POSITIONAL -> {
                if (lt(dur, 40)) caution.add("Low durability " + fmt(dur));
                if (le(pio, 3)) caution.add("Weak Piotroski " + fmt(pio));
                if (gt(debt, 2)) caution.add("High debt/equity " + fmt(debt));
                if (ge(dur, 55) && ge(val, 40) && ge(pio, 6))
                    support.add("Durability " + fmt(dur) + ", valuation " + fmt(val) + ", Piotroski " + fmt(pio));
            }
            case MULTIBAGGER -> {
                var fails = new ArrayList<String>();
                if (lt(roe3, 15)) fails.add("3Y avg ROE below 15% (" + fmt(roe3) + ")");
                if (gt(debt, 1)) fails.add("Debt/equity above 1 (" + fmt(debt) + ")");
                if (lt(pio, 6)) fails.add("Piotroski below 6 (" + fmt(pio) + ")");
                if (shortHistory) {
                    if (lt(metrics.get("rev1a"), 15)) fails.add("1Y revenue growth below 15% (" + fmt(metrics.get("rev1a")) + ")");
                } else {
                    if (lt(rev3, 15)) fails.add("3Y revenue growth below 15% (" + fmt(rev3) + ")");
                    if (lt(ni3, 15)) fails.add("3Y profit growth below 15% (" + fmt(ni3) + ")");
                }
                String size = sizeClass(mcap).toLowerCase() + " cap ₹" + fmt(mcap.setScale(0, java.math.RoundingMode.HALF_UP)) + " Cr";
                if (metrics.get(TrendlyneStockSnapshotService.SME_BOARD_FLAG) != null) size = "SME board · " + size;
                if (fails.size() >= 2) caution.addAll(fails);
                else if (noGrowthData)
                    // Growth not published yet: never a pass, but still listed so Mind can watch it.
                    neutral.add(size + " · growth figures not published yet; ROE3Y " + fmt(roe3) + ", D/E " + fmt(debt)
                        + ", Piotroski " + fmt(pio) + (fails.isEmpty() ? "" : "; " + fails.getFirst()));
                else if (shortHistory && fails.isEmpty())
                    support.add(size + " · under 3 years of results; 1Y revenue growth " + fmt(metrics.get("rev1a"))
                        + "%, ROE3Y " + fmt(roe3) + ", D/E " + fmt(debt) + ", Piotroski " + fmt(pio));
                else if (fails.size() == 1) neutral.add("Misses one check (" + size + "); " + fails.getFirst());
                else support.add(size + " · ROE3Y " + fmt(roe3) + ", D/E " + fmt(debt) + ", Piotroski " + fmt(pio)
                        + ", revenue 3Y " + fmt(rev3) + "%, profit 3Y " + fmt(ni3) + "%");
            }
        }
        Effect effect = !caution.isEmpty() ? Effect.CAUTION : !support.isEmpty() ? Effect.SUPPORTS : Effect.NEUTRAL;
        var reasons = new ArrayList<String>(caution);
        reasons.addAll(support);
        reasons.addAll(neutral);
        if (reasons.isEmpty()) reasons.add("No strong Trendlyne signal either way");
        return new Verdict(horizon, effect, List.copyOf(reasons), List.copyOf(missing), providerAsOf, age);
    }

    private static boolean lt(BigDecimal v, double x) { return v != null && v.doubleValue() < x; }
    private static boolean le(BigDecimal v, double x) { return v != null && v.doubleValue() <= x; }
    private static boolean gt(BigDecimal v, double x) { return v != null && v.doubleValue() > x; }
    private static boolean ge(BigDecimal v, double x) { return v != null && v.doubleValue() >= x; }
    private static String fmt(BigDecimal v) { return v == null ? "n/a" : v.stripTrailingZeros().toPlainString(); }
}
