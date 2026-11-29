package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.util.List;

/**
 * Deterministic daily indicators for the batch-1 swing rules. Every function evaluates the bar at
 * {@code endIndexInclusive} using only bars at or before that index (no lookahead), and throws
 * {@link IllegalArgumentException} when warm-up is insufficient so callers fail closed.
 */
final class SwingRuleIndicators {
    private SwingRuleIndicators() {}

    /** Fast stochastic %K(period) in [0,100]; 50 when the window has zero range. */
    static double stochK(List<MarketCandle> bars, int endIndexInclusive, int period) {
        requireBars(endIndexInclusive, period - 1, "stochK");
        int start = endIndexInclusive - period + 1;
        double hh = Double.NEGATIVE_INFINITY;
        double ll = Double.POSITIVE_INFINITY;
        for (int i = start; i <= endIndexInclusive; i++) {
            hh = Math.max(hh, bars.get(i).high().doubleValue());
            ll = Math.min(ll, bars.get(i).low().doubleValue());
        }
        if (hh == ll) return 50.0;
        return 100.0 * (bars.get(endIndexInclusive).close().doubleValue() - ll) / (hh - ll);
    }

    /** Stochastic %D(smooth) = mean of the last {@code smooth} values of %K(period). */
    static double stochD(List<MarketCandle> bars, int endIndexInclusive, int period, int smooth) {
        requireBars(endIndexInclusive, period - 1 + smooth - 1, "stochD");
        double sum = 0.0;
        for (int i = endIndexInclusive - smooth + 1; i <= endIndexInclusive; i++) sum += stochK(bars, i, period);
        return sum / smooth;
    }

    /**
     * Wilder ADX / +DI / -DI at {@code endIndexInclusive}. Returns {@code {plusDi, minusDi, adx}}.
     * Needs at least {@code 2*period} bars of history (one seed window of DX values).
     */
    static double[] adxDi(List<MarketCandle> bars, int endIndexInclusive, int period) {
        requireBars(endIndexInclusive, 2 * period - 1, "adx");
        double sTr = 0.0;
        double sPlus = 0.0;
        double sMinus = 0.0;
        for (int i = 1; i <= period; i++) {
            double[] m = directional(bars, i);
            sTr += m[0];
            sPlus += m[1];
            sMinus += m[2];
        }
        double[] dx = new double[endIndexInclusive + 1];
        dx[period] = dxAt(sPlus, sMinus, sTr);
        for (int i = period + 1; i <= endIndexInclusive; i++) {
            double[] m = directional(bars, i);
            sTr = sTr - sTr / period + m[0];
            sPlus = sPlus - sPlus / period + m[1];
            sMinus = sMinus - sMinus / period + m[2];
            dx[i] = dxAt(sPlus, sMinus, sTr);
        }
        double adx = 0.0;
        for (int i = period; i < 2 * period; i++) adx += dx[i];
        adx /= period;
        for (int i = 2 * period; i <= endIndexInclusive; i++) adx = (adx * (period - 1) + dx[i]) / period;
        double plusDi = sTr == 0.0 ? 0.0 : 100.0 * sPlus / sTr;
        double minusDi = sTr == 0.0 ? 0.0 : 100.0 * sMinus / sTr;
        return new double[] {plusDi, minusDi, adx};
    }

    /**
     * Supertrend(period, multiplier) at {@code endIndexInclusive}. Returns {@code {line, trend}} where
     * trend is +1 (uptrend, line = lower band) or -1 (downtrend, line = upper band).
     */
    static double[] superTrend(List<MarketCandle> bars, int endIndexInclusive, int period, double multiplier) {
        requireBars(endIndexInclusive, period + 1, "supertrend");
        double atr = 0.0;
        for (int i = 1; i <= period; i++) atr += trueRange(bars, i);
        atr /= period;
        double finalUpper = 0.0;
        double finalLower = 0.0;
        int trend = 1;
        for (int i = period; i <= endIndexInclusive; i++) {
            if (i > period) atr = (atr * (period - 1) + trueRange(bars, i)) / period;
            double hl2 = (bars.get(i).high().doubleValue() + bars.get(i).low().doubleValue()) / 2.0;
            double basicUpper = hl2 + multiplier * atr;
            double basicLower = hl2 - multiplier * atr;
            if (i == period) {
                finalUpper = basicUpper;
                finalLower = basicLower;
                trend = 1;
                continue;
            }
            double prevClose = bars.get(i - 1).close().doubleValue();
            double close = bars.get(i).close().doubleValue();
            double newUpper = (basicUpper < finalUpper || prevClose > finalUpper) ? basicUpper : finalUpper;
            double newLower = (basicLower > finalLower || prevClose < finalLower) ? basicLower : finalLower;
            if (close > finalUpper) trend = 1;
            else if (close < finalLower) trend = -1;
            finalUpper = newUpper;
            finalLower = newLower;
        }
        return new double[] {trend == 1 ? finalLower : finalUpper, trend};
    }

    private static double[] directional(List<MarketCandle> bars, int i) {
        double upMove = bars.get(i).high().doubleValue() - bars.get(i - 1).high().doubleValue();
        double downMove = bars.get(i - 1).low().doubleValue() - bars.get(i).low().doubleValue();
        double plus = upMove > downMove && upMove > 0 ? upMove : 0.0;
        double minus = downMove > upMove && downMove > 0 ? downMove : 0.0;
        return new double[] {trueRange(bars, i), plus, minus};
    }

    private static double dxAt(double sPlus, double sMinus, double sTr) {
        if (sTr == 0.0) return 0.0;
        double pDi = 100.0 * sPlus / sTr;
        double mDi = 100.0 * sMinus / sTr;
        double denom = pDi + mDi;
        return denom == 0.0 ? 0.0 : 100.0 * Math.abs(pDi - mDi) / denom;
    }

    private static double trueRange(List<MarketCandle> bars, int i) {
        double high = bars.get(i).high().doubleValue();
        double low = bars.get(i).low().doubleValue();
        double prevClose = bars.get(i - 1).close().doubleValue();
        return Math.max(high - low, Math.max(Math.abs(high - prevClose), Math.abs(low - prevClose)));
    }

    private static void requireBars(int endIndexInclusive, int requiredLookback, String name) {
        if (endIndexInclusive < requiredLookback) {
            throw new IllegalArgumentException("insufficient bars for " + name);
        }
    }
}
