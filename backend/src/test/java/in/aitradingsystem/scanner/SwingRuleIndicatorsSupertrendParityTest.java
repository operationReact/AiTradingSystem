package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.candle;

class SwingRuleIndicatorsSupertrendParityTest {
    // Frozen pre-change implementation; independent of the optimized helper.
    private static double[] reference(List<MarketCandle> bars, int endIndexInclusive, int period, double multiplier) {
        if(endIndexInclusive<period+1)throw new IllegalArgumentException("insufficient bars");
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


    private static double trueRange(List<MarketCandle> bars,int i){
        double high=bars.get(i).high().doubleValue();
        double low=bars.get(i).low().doubleValue();
        double prevClose=bars.get(i-1).close().doubleValue();
        return Math.max(high-low,Math.max(Math.abs(high-prevClose),Math.abs(low-prevClose)));
    }
    private static List<MarketCandle> fixture(int kind){
        var bars=new ArrayList<MarketCandle>();
        var random=new Random(6137L+kind);
        double prior=100;
        for(int i=0;i<75;i++){
            double close=switch(kind){
                case 0 -> 100;
                case 1 -> 100+i*.23;
                case 2 -> 100-i*.24;
                case 3 -> 100+Math.sin(i*.25)*18;
                case 4 -> prior+(random.nextDouble()-.5)*8;
                case 5 -> 100+Math.sin(i*.42)*1e-10;
                default -> i<38?100-i*.4:85+(i-38)*1.2;
            };
            double width=kind==5?1e-9:1;
            bars.add(candle(i,close,close+width,close-width,close,1000));
            prior=close;
        }
        return List.copyOf(bars);
    }
    private static void exact(double[] expected,double[] actual,String label){
        assertEquals(2,actual.length);
        for(int i=0;i<2;i++)
            assertEquals(Double.doubleToRawLongBits(expected[i]),Double.doubleToRawLongBits(actual[i]),label);
    }
    @Test void adjacentValuesMatchIndependentReferenceAndTrendFlips(){
        int bullish=0,bearish=0;
        for(int kind=0;kind<7;kind++){
            var bars=fixture(kind);
            for(int period:new int[]{1,7,10,14,20})
                for(double multiplier:new double[]{1,2.5,3,4})
                    for(int end=period+2;end<bars.size();end++){
                        String label=kind+":"+period+":"+multiplier+":"+end;
                        var previous=reference(bars,end-1,period,multiplier);
                        var current=reference(bars,end,period,multiplier);
                        var pair=SwingRuleIndicators.superTrendPair(bars,end,period,multiplier);
                        exact(previous,pair.previous(),label);
                        exact(current,pair.current(),label);
                        exact(current,SwingRuleIndicators.superTrend(bars,end,period,multiplier),label);
                        exact(current,SwingRuleIndicators.superTrendPair(bars.subList(0,end+1),end,period,multiplier).current(),label);
                        boolean up=previous[1]<0&&current[1]>0;
                        boolean down=previous[1]>0&&current[1]<0;
                        assertEquals(up,pair.previous()[1]<0&&pair.current()[1]>0,label);
                        assertEquals(down,pair.previous()[1]>0&&pair.current()[1]<0,label);
                        if(up)bullish++;
                        if(down)bearish++;
                    }
        }
        assertTrue(bullish>0);
        assertTrue(bearish>0);
    }
    @Test void pairRequiresBothCompletedWarmupPrefixes(){
        var bars=fixture(0);
        assertThrows(IllegalArgumentException.class,()->SwingRuleIndicators.superTrendPair(bars,11,10,3));
        var pair=SwingRuleIndicators.superTrendPair(bars,12,10,3);
        exact(reference(bars,11,10,3),pair.previous(),"first previous");
        exact(reference(bars,12,10,3),pair.current(),"first current");
    }
    private static final class CountedBars extends AbstractList<MarketCandle>{
        private final List<MarketCandle> bars;
        private int reads;
        CountedBars(List<MarketCandle> bars){this.bars=bars;}
        @Override public MarketCandle get(int index){reads++;return bars.get(index);}
        @Override public int size(){return bars.size();}
    }
    @Test void onePrefixTraversalEliminatesRepeatedAtrAndBandWork(){
        var bars=fixture(3);
        var oldBars=new CountedBars(bars);
        var newBars=new CountedBars(bars);
        var previous=reference(oldBars,72,10,3);
        var current=reference(oldBars,73,10,3);
        var pair=SwingRuleIndicators.superTrendPair(newBars,73,10,3);
        exact(previous,pair.previous(),"previous");
        exact(current,pair.current(),"current");
        assertEquals(939,oldBars.reads);
        assertEquals(473,newBars.reads);
    }
}
