package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;

/** Identical directional candle geometry shared by the price-action and structure-volume
 * research families. Reflection changes only geometry, never the original risk prices.
 * No cross-prefix or cross-instrument state. */
record OrientedResearchBar(double open,double high,double low,double close,long volume) {
    static OrientedResearchBar of(MarketCandle b,boolean isLong) {
        return isLong
                ?new OrientedResearchBar(b.open().doubleValue(),b.high().doubleValue(),b.low().doubleValue(),b.close().doubleValue(),b.volume())
                :new OrientedResearchBar(-b.open().doubleValue(),-b.low().doubleValue(),-b.high().doubleValue(),-b.close().doubleValue(),b.volume());
    }
    double range() { return high-low; }
    double body() { return Math.abs(close-open); }
    double lowerWick() { return Math.min(open,close)-low; }
    double upperWick() { return high-Math.max(open,close); }
    boolean bullish() { return close>open; }
    boolean bearish() { return close<open; }
}
