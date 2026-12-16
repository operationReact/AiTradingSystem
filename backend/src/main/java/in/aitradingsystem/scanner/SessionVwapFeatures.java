package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Session-open candle typical-price VWAP, using the existing exact decimal
 * numerator and scale-12 HALF_UP final division. Callers retain responsibility
 * for session identity, contiguous completed bars, positive volume and freshness.
 * Not equivalent to trade-level, rolling, or differently rounded VWAP.
 */
final class SessionVwapFeatures {
    private SessionVwapFeatures() {}
    static BigDecimal at(List<MarketCandle> bars,int endInclusive) {
        return range(bars,endInclusive,endInclusive).getFirst();
    }

    /** Returns only requested inclusive prefix values in chronological order. */
    static List<BigDecimal> range(List<MarketCandle> bars,int firstInclusive,int endInclusive) {
        if(firstInclusive<0 || endInclusive<firstInclusive || endInclusive>=bars.size())
            throw new IllegalArgumentException("invalid VWAP prefix range");
        BigDecimal weighted=BigDecimal.ZERO,volume=BigDecimal.ZERO;
        var values=new ArrayList<BigDecimal>(endInclusive-firstInclusive+1);
        for(int i=0;i<=endInclusive;i++){
            var bar=bars.get(i);
            var v=BigDecimal.valueOf(bar.volume());
            weighted=weighted.add(bar.high().add(bar.low()).add(bar.close()).multiply(v));
            volume=volume.add(v);
            if(i>=firstInclusive)
                values.add(weighted.divide(volume.multiply(BigDecimal.valueOf(3)),12,RoundingMode.HALF_UP));
        }
        return List.copyOf(values);
    }
}
