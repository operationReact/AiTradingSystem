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
        return computeSuperTrend(bars,endIndexInclusive,period,multiplier,null);
    }

    /** Adjacent completed-bar values, computed from one identical ATR/band prefix. */
    record SuperTrendPair(double[] previous,double[] current) {}

    static SuperTrendPair superTrendPair(List<MarketCandle> bars,int endIndexInclusive,int period,double multiplier){
        requireBars(endIndexInclusive-1,period+1,"supertrend");
        double[] previous=new double[2];
        double[] current=computeSuperTrend(bars,endIndexInclusive,period,multiplier,previous);
        return new SuperTrendPair(previous,current);
    }

    private static double[] computeSuperTrend(List<MarketCandle> bars,int endIndexInclusive,int period,
            double multiplier,double[] previous){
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
            if(previous!=null && i==endIndexInclusive-1){
                previous[0]=trend==1?finalLower:finalUpper;
                previous[1]=trend;
            }
        }
        return new double[] {trend == 1 ? finalLower : finalUpper, trend};
    }

    /** Chaikin Money Flow(period) in [-1,1]: sum(MFM*volume)/sum(volume) over the window; 0 if no volume. */
    static double cmf(List<MarketCandle> bars, int endIndexInclusive, int period) {
        requireBars(endIndexInclusive, period - 1, "cmf");
        double flow = 0.0;
        double vol = 0.0;
        for (int i = endIndexInclusive - period + 1; i <= endIndexInclusive; i++) {
            MarketCandle b = bars.get(i);
            double h = b.high().doubleValue();
            double l = b.low().doubleValue();
            double c = b.close().doubleValue();
            double mfm = h == l ? 0.0 : ((c - l) - (h - c)) / (h - l);
            flow += mfm * b.volume();
            vol += b.volume();
        }
        return vol == 0.0 ? 0.0 : flow / vol;
    }

    /** Money Flow Index(period) in [0,100] over the window ending at endIndexInclusive; 50 if no flow. */
    static double mfi(List<MarketCandle> bars, int endIndexInclusive, int period) {
        requireBars(endIndexInclusive, period, "mfi");
        double pos = 0.0;
        double neg = 0.0;
        for (int i = endIndexInclusive - period + 1; i <= endIndexInclusive; i++) {
            double tp = typical(bars, i);
            double prevTp = typical(bars, i - 1);
            double raw = tp * bars.get(i).volume();
            if (tp > prevTp) pos += raw;
            else if (tp < prevTp) neg += raw;
        }
        if (neg == 0.0) return pos == 0.0 ? 50.0 : 100.0;
        return 100.0 - 100.0 / (1.0 + pos / neg);
    }

    private static double typical(List<MarketCandle> bars, int i) {
        MarketCandle b = bars.get(i);
        return (b.high().doubleValue() + b.low().doubleValue() + b.close().doubleValue()) / 3.0;
    }

    /** Donchian-style midpoint (highest high + lowest low) / 2 over the window ending at endIndexInclusive. */
    static double midpoint(List<MarketCandle> bars, int endIndexInclusive, int period) {
        requireBars(endIndexInclusive, period - 1, "midpoint");
        double hh = Double.NEGATIVE_INFINITY;
        double ll = Double.POSITIVE_INFINITY;
        for (int i = endIndexInclusive - period + 1; i <= endIndexInclusive; i++) {
            hh = Math.max(hh, bars.get(i).high().doubleValue());
            ll = Math.min(ll, bars.get(i).low().doubleValue());
        }
        return (hh + ll) / 2.0;
    }

    /**
     * Wilder Parabolic SAR (step 0.02, max 0.20) at endIndexInclusive. Returns {sar, trend} where trend is
     * +1 (uptrend, SAR below price) or -1 (downtrend, SAR above price). Needs at least 3 bars.
     */
    static double[] parabolicSar(List<MarketCandle> bars, int endIndexInclusive) {
        requireBars(endIndexInclusive, 2, "psar");
        final double step = 0.02;
        final double maxAf = 0.20;
        boolean up = bars.get(1).close().doubleValue() >= bars.get(0).close().doubleValue();
        double sar = up ? bars.get(0).low().doubleValue() : bars.get(0).high().doubleValue();
        double ep = up ? bars.get(0).high().doubleValue() : bars.get(0).low().doubleValue();
        double af = step;
        for (int i = 1; i <= endIndexInclusive; i++) {
            double high = bars.get(i).high().doubleValue();
            double low = bars.get(i).low().doubleValue();
            if (up) {
                sar = sar + af * (ep - sar);
                sar = Math.min(sar, bars.get(i - 1).low().doubleValue());
                if (i >= 2) sar = Math.min(sar, bars.get(i - 2).low().doubleValue());
                if (low < sar) {
                    up = false;
                    sar = ep;
                    ep = low;
                    af = step;
                } else if (high > ep) {
                    ep = high;
                    af = Math.min(af + step, maxAf);
                }
            } else {
                sar = sar + af * (ep - sar);
                sar = Math.max(sar, bars.get(i - 1).high().doubleValue());
                if (i >= 2) sar = Math.max(sar, bars.get(i - 2).high().doubleValue());
                if (high > sar) {
                    up = true;
                    sar = ep;
                    ep = high;
                    af = step;
                } else if (low < ep) {
                    ep = low;
                    af = Math.min(af + step, maxAf);
                }
            }
        }
        return new double[] {sar, up ? 1 : -1};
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
