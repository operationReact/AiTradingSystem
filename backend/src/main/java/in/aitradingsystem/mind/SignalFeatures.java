package in.aitradingsystem.mind;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy-independent indicator snapshot at the signal candle, recorded so every trade card can show
 * the actual numbers behind a decision and outcomes can later be grouped by them. Read-only maths over
 * the same chronological candles the strategy saw; values are null when there is not enough history.
 */
public final class SignalFeatures {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private SignalFeatures() {}

    public static Map<String, Object> of(List<MarketCandle> candles) { return of(candles, true); }

    /** Daily bars have no intraday session, so VWAP and session range are left out. */
    public static Map<String, Object> daily(List<MarketCandle> candles) { return of(candles, false); }

    static Map<String, Object> of(List<MarketCandle> candles, boolean intraday) {
        var out = new LinkedHashMap<String, Object>();
        if (candles == null || candles.isEmpty()) return out;
        var last = candles.getLast();
        double close = last.close().doubleValue();
        out.put("close", round(close, 2));
        out.put("volume", last.volume());
        Double volRatio = volumeRatio(candles, 20);
        if (volRatio != null) out.put("volumeRatio20", round(volRatio, 2));
        Double rsi = rsi(candles, 14);
        if (rsi != null) out.put("rsi14", round(rsi, 1));
        Double ema = ema(candles, 20);
        if (ema != null) {
            out.put("ema20", round(ema, 2));
            out.put("aboveEma20", close > ema);
        }
        Double atr = atr(candles, 14);
        if (atr != null && close > 0) out.put("atr14Percent", round(atr * 100 / close, 2));
        if (!intraday) {
            double open = last.open().doubleValue();
            if (open > 0) out.put("sessionChangePercent", round((close - open) * 100 / open, 2));
            if (candles.size() >= 2) {
                double prev = candles.get(candles.size() - 2).close().doubleValue();
                if (prev > 0) out.put("dayChangePercent", round((close - prev) * 100 / prev, 2));
            }
            return out;
        }
        LocalDate day = last.candleTime().atZone(IST).toLocalDate();
        var session = candles.stream().filter(c -> c.candleTime().atZone(IST).toLocalDate().equals(day)).toList();
        Double vwap = vwap(session);
        if (vwap != null && vwap > 0) {
            out.put("vwap", round(vwap, 2));
            out.put("vwapDistancePercent", round((close - vwap) * 100 / vwap, 2));
        }
        if (!session.isEmpty()) {
            double open = session.getFirst().open().doubleValue();
            if (open > 0) out.put("sessionChangePercent", round((close - open) * 100 / open, 2));
            out.put("sessionHigh", round(session.stream().mapToDouble(c -> c.high().doubleValue()).max().orElse(close), 2));
            out.put("sessionLow", round(session.stream().mapToDouble(c -> c.low().doubleValue()).min().orElse(close), 2));
        }
        return out;
    }

    static Double volumeRatio(List<MarketCandle> c, int n) {
        if (c.size() < n + 1) return null;
        double sum = 0;
        for (int i = c.size() - 1 - n; i < c.size() - 1; i++) sum += c.get(i).volume();
        double avg = sum / n;
        return avg <= 0 ? null : c.getLast().volume() / avg;
    }

    static Double rsi(List<MarketCandle> c, int n) {
        if (c.size() < n + 1) return null;
        double gain = 0, loss = 0;
        for (int i = 1; i <= n; i++) {
            double d = c.get(i).close().doubleValue() - c.get(i - 1).close().doubleValue();
            if (d > 0) gain += d; else loss -= d;
        }
        gain /= n; loss /= n;
        for (int i = n + 1; i < c.size(); i++) {
            double d = c.get(i).close().doubleValue() - c.get(i - 1).close().doubleValue();
            gain = (gain * (n - 1) + Math.max(d, 0)) / n;
            loss = (loss * (n - 1) + Math.max(-d, 0)) / n;
        }
        if (loss == 0) return gain == 0 ? 50.0 : 100.0;
        return 100 - 100 / (1 + gain / loss);
    }

    static Double ema(List<MarketCandle> c, int n) {
        if (c.size() < n) return null;
        double k = 2.0 / (n + 1);
        double e = 0;
        for (int i = 0; i < n; i++) e += c.get(i).close().doubleValue();
        e /= n;
        for (int i = n; i < c.size(); i++) e = c.get(i).close().doubleValue() * k + e * (1 - k);
        return e;
    }

    static Double atr(List<MarketCandle> c, int n) {
        if (c.size() < n + 1) return null;
        double sum = 0;
        for (int i = c.size() - n; i < c.size(); i++) {
            double h = c.get(i).high().doubleValue(), l = c.get(i).low().doubleValue();
            double pc = c.get(i - 1).close().doubleValue();
            sum += Math.max(h - l, Math.max(Math.abs(h - pc), Math.abs(l - pc)));
        }
        return sum / n;
    }

    static Double vwap(List<MarketCandle> session) {
        double pv = 0, v = 0;
        for (var c : session) {
            double typical = (c.high().doubleValue() + c.low().doubleValue() + c.close().doubleValue()) / 3;
            pv += typical * c.volume();
            v += c.volume();
        }
        return v <= 0 ? null : pv / v;
    }

    static double round(double v, int places) {
        return BigDecimal.valueOf(v).setScale(places, RoundingMode.HALF_UP).doubleValue();
    }
}
