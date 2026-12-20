package in.aitradingsystem.api;

import java.util.Map;

/** Plain-language names for strategy codes shown to the owner. Display text only. */
public final class MindStrategyGlossary {
    private MindStrategyGlossary() {}
    public record Entry(String code, String name, String plain) {}

    private static Entry e(String code, String name, String plain) { return new Entry(code, name, plain); }

    static final Map<String, Entry> ENTRIES = Map.ofEntries(
        // Equity intraday (5-minute candles)
        Map.entry("STR-003", e("STR-003", "Supertrend flip", "Price crossed the Supertrend line, a volatility-based trend marker, so the short-term trend has turned.")),
        Map.entry("STR-004", e("STR-004", "ADX trend strength", "ADX shows a strong trend and the +DI/-DI lines point the same way, so the move has real force behind it.")),
        Map.entry("STR-005", e("STR-005", "MACD trend", "MACD moved to the trend side of zero: the faster average is pulling away from the slower one.")),
        Map.entry("STR-006", e("STR-006", "Ichimoku cloud", "Price broke out of the Ichimoku cloud, a common sign that a new trend is starting.")),
        Map.entry("STR-007", e("STR-007", "Parabolic SAR flip", "The Parabolic SAR dots switched sides of the price, signalling a trend reversal.")),
        Map.entry("STR-008", e("STR-008", "Donchian trend", "Price crossed above the highest high (or below the lowest low) of the recent candles.")),
        Map.entry("STR-009", e("STR-009", "Multi-timeframe trend", "Short and longer intraday timeframes point in the same direction, so the trend is aligned.")),
        Map.entry("STR-010", e("STR-010", "20 EMA pullback", "In an uptrend, price dipped to its 20-candle average and bounced off it.")),
        Map.entry("STR-011", e("STR-011", "Anchored VWAP trend", "Price is holding above the volume-weighted average price from the session start, so buyers are in control.")),
        Map.entry("STR-012", e("STR-012", "Higher highs, higher lows", "Each swing is making a higher high and a higher low: a clean intraday uptrend structure.")),
        Map.entry("STR-013", e("STR-013", "RSI momentum", "RSI crossed back above 50, so momentum has shifted to buyers.")),
        Map.entry("STR-015", e("STR-015", "Rate-of-change acceleration", "The speed of the price move is increasing, not just the price itself.")),
        Map.entry("STR-016", e("STR-016", "MACD signal crossover", "The MACD line crossed its signal line, an early momentum turn.")),
        Map.entry("STR-018", e("STR-018", "Stochastic momentum", "Stochastic turned up from oversold, so selling pressure is fading.")),
        Map.entry("STR-019", e("STR-019", "Momentum divergence", "Price made a new low but momentum did not, a hint the fall is losing strength.")),
        Map.entry("STR-020", e("STR-020", "Momentum ignition", "A sudden burst of price and volume started a move.")),
        Map.entry("STR-021", e("STR-021", "Trend continuation", "After a short pause, price resumed moving in the direction of the main trend.")),
        Map.entry("STR-022", e("STR-022", "TSI momentum", "The True Strength Index crossed its signal line, a smoothed momentum turn.")),
        Map.entry("STR-025", e("STR-025", "Donchian channel breakout", "Price broke out of its recent high-low channel.")),
        Map.entry("STR-027", e("STR-027", "Volatility breakout", "Price moved further than its normal range in one go, often the start of a bigger move.")),
        Map.entry("STR-028", e("STR-028", "Consolidation breakout", "Price broke out of a tight sideways range.")),
        Map.entry("STR-029", e("STR-029", "Darvas box breakout", "Price broke above a box formed by recent highs and lows.")),
        Map.entry("STR-030", e("STR-030", "Flag breakout", "After a sharp move and a small drifting pause (the flag), price broke out again.")),
        Map.entry("STR-031", e("STR-031", "Triangle breakout", "Price broke out of a narrowing triangle pattern.")),
        Map.entry("STR-032", e("STR-032", "Cup and handle", "A rounded base followed by a small dip (the handle) and a breakout above it.")),
        Map.entry("STR-034", e("STR-034", "Range expansion breakout", "A candle much larger than recent ones broke the range.")),
        Map.entry("STR-038", e("STR-038", "Bollinger band reversion", "Price dipped below the lower Bollinger band and closed back inside, so it often bounces toward the middle band.")),
        Map.entry("STR-039", e("STR-039", "VWAP reclaim", "Price fell below VWAP and then climbed back above it, a sign buyers stepped in.")),
        Map.entry("STR-040", e("STR-040", "Z-score reversion", "Price moved unusually far from its average (in standard deviations) and is expected to snap back.")),
        Map.entry("STR-041", e("STR-041", "Keltner channel reversion", "Price stretched outside its ATR-based Keltner channel and turned back toward the middle.")),
        Map.entry("STR-044", e("STR-044", "Short-term oversold bounce", "Fast RSI was deeply oversold on 5-minute candles and then turned up.")),
        Map.entry("STR-045", e("STR-045", "Distance-from-average reversion", "Price is far below its moving average and these gaps usually close.")),
        Map.entry("STR-046", e("STR-046", "Reversion after panic", "A sharp panic drop on high volume, followed by the first sign of recovery.")),
        // Equity swing (daily candles)
        Map.entry("SWING_52W_HIGH_BREAKOUT_V1", e("SWING_52W_HIGH_BREAKOUT_V1", "52-week high breakout", "Price closed at a new 52-week high: no overhead sellers from the past year.")),
        Map.entry("SWING_ADX_DI_CROSS_V1", e("SWING_ADX_DI_CROSS_V1", "ADX directional cross", "+DI crossed above -DI with ADX rising, so a trend is forming on the daily chart.")),
        Map.entry("SWING_ATR_TREND_V1", e("SWING_ATR_TREND_V1", "ATR trend", "Price is holding above its volatility-adjusted trend line.")),
        Map.entry("SWING_BOLLINGER_REVERSION_V1", e("SWING_BOLLINGER_REVERSION_V1", "Bollinger band reversion", "Price closed back inside the lower Bollinger band after dipping below it: a likely bounce.")),
        Map.entry("SWING_CMF_ZERO_CROSS_V1", e("SWING_CMF_ZERO_CROSS_V1", "Money flow turns positive", "Chaikin Money Flow crossed above zero, so more money is flowing in than out.")),
        Map.entry("SWING_DONCHIAN_BREAKOUT_V1", e("SWING_DONCHIAN_BREAKOUT_V1", "20-day breakout", "Price closed above the highest high of the last 20 days.")),
        Map.entry("SWING_EMA_CROSS_V1", e("SWING_EMA_CROSS_V1", "Moving average cross", "The faster daily average crossed above the slower one: the trend is turning up.")),
        Map.entry("SWING_EMA_PULLBACK_V1", e("SWING_EMA_PULLBACK_V1", "Pullback in an uptrend", "In an uptrend, price pulled back to its moving average and held.")),
        Map.entry("SWING_GOLDEN_REGIME_PULLBACK_V1", e("SWING_GOLDEN_REGIME_PULLBACK_V1", "Golden-cross pullback", "50-day average is above the 200-day (a long-term uptrend) and price dipped to a buy zone.")),
        Map.entry("SWING_ICHIMOKU_CLOUD_BREAKOUT_V1", e("SWING_ICHIMOKU_CLOUD_BREAKOUT_V1", "Ichimoku cloud breakout", "Price closed above the Ichimoku cloud on the daily chart.")),
        Map.entry("SWING_KELTNER_LOWER_RECLAIM_V1", e("SWING_KELTNER_LOWER_RECLAIM_V1", "Keltner lower-band reclaim", "Price closed back above the lower Keltner band after dipping under it.")),
        Map.entry("SWING_MACD_CROSS_V1", e("SWING_MACD_CROSS_V1", "MACD cross", "Daily MACD crossed above its signal line: momentum turning up.")),
        Map.entry("SWING_MANUAL_POLICY_V1", e("SWING_MANUAL_POLICY_V1", "Manual policy", "Matches the manually configured swing policy.")),
        Map.entry("SWING_MFI_RECLAIM_V1", e("SWING_MFI_RECLAIM_V1", "Money flow index reclaim", "MFI climbed back above oversold, so buying volume is returning.")),
        Map.entry("SWING_NEW_HIGH_VOLUME_V1", e("SWING_NEW_HIGH_VOLUME_V1", "New high on volume", "A new high made on above-average volume, so the breakout has participation.")),
        Map.entry("SWING_PSAR_FLIP_V1", e("SWING_PSAR_FLIP_V1", "Parabolic SAR flip", "Daily Parabolic SAR flipped below the price: trend turned up.")),
        Map.entry("SWING_RSI2_MEANREV_V1", e("SWING_RSI2_MEANREV_V1", "RSI(2) oversold bounce", "2-day RSI dropped under 10 in an uptrend; sharp dips like this often bounce within days.")),
        Map.entry("SWING_RSI_MOMENTUM_V1", e("SWING_RSI_MOMENTUM_V1", "RSI momentum", "Daily RSI moved back above 50, so buyers are in control again.")),
        Map.entry("SWING_STOCHASTIC_MOMENTUM_V1", e("SWING_STOCHASTIC_MOMENTUM_V1", "Stochastic momentum", "Stochastic crossed up from below 20: selling pressure is fading.")),
        Map.entry("SWING_SUPERTREND_FLIP_V1", e("SWING_SUPERTREND_FLIP_V1", "Supertrend flip", "Daily Supertrend flipped to bullish.")),
        // Options
        Map.entry("strategy.STR-181", e("STR-181", "Long call", "Buy a call option to profit if the index rises.")),
        Map.entry("strategy.STR-182", e("STR-182", "Long put", "Buy a put option to profit if the index falls.")),
        Map.entry("strategy.STR-183", e("STR-183", "Bull call spread", "Buy a call and sell a higher call: a cheaper bet on a moderate rise.")),
        Map.entry("strategy.STR-184", e("STR-184", "Bear put spread", "Buy a put and sell a lower put: a cheaper bet on a moderate fall.")),
        Map.entry("strategy.STR-196", e("STR-196", "Iron condor", "Sell options on both sides to profit if the index stays in a range.")));

    public static Entry of(String code) {
        if (code == null) return new Entry("", "Unnamed strategy", "");
        var hit = ENTRIES.get(code);
        if (hit == null) hit = ENTRIES.get(code.replaceFirst("^strategy\\.", ""));
        if (hit != null) return hit;
        String pretty = code.replaceFirst("^strategy\\.", "").replaceFirst("^(SWING|POSITIONAL)_", "")
            .replaceFirst("_V\\d+$", "").replace('_', ' ').toLowerCase();
        return new Entry(code, pretty.isEmpty() ? code : Character.toUpperCase(pretty.charAt(0)) + pretty.substring(1), "");
    }
}
