package in.aitradingsystem.mind;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Per-room PAPER trade sizing. There is no wallet: size comes only from the room's rule.
 * Equity and futures use fixed risk (quantity = risk / loss per unit at the stop), capped by a
 * maximum investment; a stop wider than the room allows skips the trade. Multibagger uses a fixed
 * investment. Option baskets trade one lot and are skipped when their maximum loss exceeds the cap.
 * Amounts are experimental defaults agreed for paper evaluation, not live-money advice.
 */
public final class PaperSizingPolicy {
    public enum Method { FIXED_RISK, FIXED_INVESTMENT, RISK_BASED_LOTS, ONE_LOT_BASKET }

    public record Rule(String engine, Method method, long riskPaise, long maxInvestPaise,
            BigDecimal maxStopPercent, long fixedInvestPaise, int maxLots, long maxBasketLossPaise) {}

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    static final Map<String, Rule> RULES = Map.of(
        "EQUITY_INTRADAY", new Rule("EQUITY_INTRADAY", Method.FIXED_RISK, 50_000, 5_000_000, null, 0, 0, 0),
        "EQUITY_SWING", new Rule("EQUITY_SWING", Method.FIXED_RISK, 100_000, 10_000_000, new BigDecimal("8"), 0, 0, 0),
        "EQUITY_POSITIONAL", new Rule("EQUITY_POSITIONAL", Method.FIXED_RISK, 150_000, 15_000_000, new BigDecimal("12"), 0, 0, 0),
        "MULTIBAGGER", new Rule("MULTIBAGGER", Method.FIXED_INVESTMENT, 0, 2_500_000, null, 2_500_000, 0, 0),
        "FUTURES_INTRADAY", new Rule("FUTURES_INTRADAY", Method.RISK_BASED_LOTS, 200_000, 0, null, 0, 2, 0),
        "FUTURES_POSITIONAL", new Rule("FUTURES_POSITIONAL", Method.RISK_BASED_LOTS, 400_000, 0, null, 0, 2, 0),
        "OPTIONS_INTRADAY", new Rule("OPTIONS_INTRADAY", Method.ONE_LOT_BASKET, 0, 0, null, 0, 1, 500_000),
        "OPTIONS_POSITIONAL", new Rule("OPTIONS_POSITIONAL", Method.ONE_LOT_BASKET, 0, 0, null, 0, 1, 1_500_000));

    private PaperSizingPolicy() {}

    public static Rule rule(String engine) {
        var r = engine == null ? null : RULES.get(engine);
        if (r == null) throw new IllegalArgumentException("No paper sizing rule for engine " + engine);
        return r;
    }

    /** Why a trade was sized to zero, or null when it can be taken. */
    public record Sized(int quantity, long plannedRiskPaise, long investPaise, String skipReason) {
        static Sized skip(String reason) { return new Sized(0, 0, 0, reason); }
    }

    /**
     * Long cash-equity quantity. {@code costPerShare} is an allowance for charges per share and is
     * counted in the loss at the stop. Never rounds up past the risk or investment limit.
     */
    public static Sized equity(String engine, BigDecimal price, BigDecimal stop, BigDecimal costPerShare) {
        var r = rule(engine);
        if (price == null || price.signum() <= 0) return Sized.skip("PRICE_UNAVAILABLE");
        BigDecimal cost = costPerShare == null ? BigDecimal.ZERO : costPerShare.max(BigDecimal.ZERO);
        BigDecimal maxInvest = rupees(r.maxInvestPaise());
        if (r.method() == Method.FIXED_INVESTMENT) {
            int qty = maxInvest.divide(price.add(cost), 0, RoundingMode.DOWN).intValueExact();
            if (qty < 1) return Sized.skip("PRICE_ABOVE_FIXED_INVESTMENT");
            return new Sized(qty, 0, paise(price.multiply(BigDecimal.valueOf(qty))), null);
        }
        if (r.method() != Method.FIXED_RISK) throw new IllegalArgumentException(engine + " is not an equity room");
        if (stop == null || stop.signum() <= 0 || stop.compareTo(price) >= 0) return Sized.skip("STOP_INVALID");
        BigDecimal stopPct = price.subtract(stop).multiply(HUNDRED).divide(price, 4, RoundingMode.HALF_UP);
        if (r.maxStopPercent() != null && stopPct.compareTo(r.maxStopPercent()) > 0) return Sized.skip("STOP_TOO_WIDE");
        BigDecimal lossPerShare = price.subtract(stop).add(cost);
        int byRisk = rupees(r.riskPaise()).divide(lossPerShare, 0, RoundingMode.DOWN).intValueExact();
        int byInvest = maxInvest.divide(price, 0, RoundingMode.DOWN).intValueExact();
        int qty = Math.min(byRisk, byInvest);
        if (qty < 1) return Sized.skip(byRisk < 1 ? "RISK_TOO_SMALL_FOR_ONE_SHARE" : "PRICE_ABOVE_MAX_INVESTMENT");
        return new Sized(qty, paise(lossPerShare.multiply(BigDecimal.valueOf(qty))),
            paise(price.multiply(BigDecimal.valueOf(qty))), null);
    }

    /** Futures lots: as many whole lots as the risk allows, up to the room's lot cap; never rounds up. */
    public static Sized futuresLots(String engine, BigDecimal price, BigDecimal stop, int lotSize, boolean longSide) {
        var r = rule(engine);
        if (r.method() != Method.RISK_BASED_LOTS) throw new IllegalArgumentException(engine + " is not a futures room");
        if (price == null || stop == null || lotSize < 1) return Sized.skip("PRICE_OR_LOT_UNAVAILABLE");
        BigDecimal perUnit = longSide ? price.subtract(stop) : stop.subtract(price);
        if (perUnit.signum() <= 0) return Sized.skip("STOP_INVALID");
        BigDecimal perLot = perUnit.multiply(BigDecimal.valueOf(lotSize));
        int lots = Math.min(r.maxLots(), rupees(r.riskPaise()).divide(perLot, 0, RoundingMode.DOWN).intValueExact());
        if (lots < 1) return Sized.skip("ONE_LOT_RISK_ABOVE_LIMIT");
        return new Sized(lots, paise(perLot.multiply(BigDecimal.valueOf(lots))), 0, null);
    }

    /** One-lot option basket: allowed when its estimated maximum loss is within the room cap. */
    public static Sized optionBasket(String engine, long maxLossPaise) {
        var r = rule(engine);
        if (r.method() != Method.ONE_LOT_BASKET) throw new IllegalArgumentException(engine + " is not an options room");
        if (maxLossPaise <= 0) return Sized.skip("BASKET_MAX_LOSS_UNKNOWN");
        if (maxLossPaise > r.maxBasketLossPaise()) return Sized.skip("BASKET_MAX_LOSS_ABOVE_LIMIT");
        return new Sized(1, maxLossPaise, 0, null);
    }

    /** Most premium one intraday bought call or put may use; owner decision of 23 Dec 2026. */
    public static final long MAX_BOUGHT_PREMIUM_PAISE = 2_000_000;

    /**
     * One lot of a bought call or put. The planned loss is the premium stop plus round-trip cost and must
     * fit the room's basket limit. A price gap can still lose more, up to the whole premium.
     */
    public static Sized boughtOption(String engine, long premiumPaise, int stopBps, long roundTripCostPaise) {
        var r = rule(engine);
        if (r.method() != Method.ONE_LOT_BASKET) throw new IllegalArgumentException(engine + " is not an options room");
        if (premiumPaise <= 0 || stopBps <= 0 || roundTripCostPaise < 0) return Sized.skip("BASKET_MAX_LOSS_UNKNOWN");
        if (premiumPaise > MAX_BOUGHT_PREMIUM_PAISE) return Sized.skip("PREMIUM_ABOVE_LIMIT");
        long planned = Math.addExact(Math.multiplyExact(premiumPaise, (long) stopBps) / 10_000, roundTripCostPaise);
        if (planned > r.maxBasketLossPaise()) return Sized.skip("PLANNED_STOP_LOSS_ABOVE_LIMIT");
        return new Sized(1, planned, premiumPaise, null);
    }

    static BigDecimal rupees(long paise) { return BigDecimal.valueOf(paise, 2); }
    static long paise(BigDecimal rupees) { return rupees.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact(); }
}
