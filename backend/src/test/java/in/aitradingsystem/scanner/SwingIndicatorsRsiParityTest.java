package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.candle;

class SwingIndicatorsRsiParityTest {
    // Frozen, independent pre-change implementation.
    private static double reference(List<MarketCandle> bars, int endIndexInclusive, int period) {
        if (period <= 0 || endIndexInclusive - period < 0) throw new IllegalArgumentException("insufficient bars for rsi");
        // Seed average gain/loss over the first `period` changes (indices 1..period).
        double gain = 0.0;
        double loss = 0.0;
        for (int i = 1; i <= period; i++) {
            double change = bars.get(i).close().doubleValue() - bars.get(i - 1).close().doubleValue();
            if (change >= 0) gain += change; else loss -= change;
        }
        double avgGain = gain / period;
        double avgLoss = loss / period;
        for (int i = period + 1; i <= endIndexInclusive; i++) {
            double change = bars.get(i).close().doubleValue() - bars.get(i - 1).close().doubleValue();
            double g = change >= 0 ? change : 0.0;
            double l = change < 0 ? -change : 0.0;
            avgGain = (avgGain * (period - 1) + g) / period;
            avgLoss = (avgLoss * (period - 1) + l) / period;
        }
        if (avgLoss == 0.0) return avgGain == 0.0 ? 50.0 : 100.0;
        double rs = avgGain / avgLoss;
        return 100.0 - (100.0 / (1.0 + rs));
    }


    private static List<MarketCandle> fixture(int kind){
        var bars=new ArrayList<MarketCandle>();
        var random=new Random(6149L+kind);
        double prior=100;
        for(int i=0;i<75;i++){
            double close=switch(kind){
                case 0 -> 100;
                case 1 -> 100+i*.23;
                case 2 -> 100-i*.24;
                case 3 -> 100+Math.sin(i*.25)*18;
                case 4 -> prior+(random.nextDouble()-.5)*8;
                case 5 -> 100+Math.sin(i*.42)*1e-10;
                default -> i%2==0?100.000001:99.999999;
            };
            bars.add(candle(i,close,close+1,close-1,close,1000));
            prior=close;
        }
        return List.copyOf(bars);
    }
    private static void exact(double expected,double actual,String label){
        assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual),label);
    }
    @Test void everyPrefixMatchesOriginalWilderArithmeticAndCrossings(){
        for(int kind=0;kind<7;kind++){
            var bars=fixture(kind);
            for(int period:new int[]{1,2,7,14,21,30})
                for(int end=period+1;end<bars.size();end++){
                    String label=kind+":"+period+":"+end;
                    double prev=reference(bars,end-1,period),now=reference(bars,end,period);
                    var pair=SwingIndicators.rsiPair(bars,end,period);
                    exact(prev,pair.previous(),label);
                    exact(now,pair.current(),label);
                    exact(now,SwingIndicators.rsi(bars,end,period),label);
                    exact(now,SwingIndicators.rsiPair(bars.subList(0,end+1),end,period).current(),label);
                    for(double threshold:new double[]{10,20,30,40,50,70,80}){
                        assertEquals(prev<=threshold&&now>threshold,pair.previous()<=threshold&&pair.current()>threshold,label);
                        assertEquals(prev>=threshold&&now<threshold,pair.previous()>=threshold&&pair.current()<threshold,label);
                    }
                }
        }
    }
    @Test void flatRisingFallingAndWarmup(){
        assertEquals(50.0,SwingIndicators.rsiPair(fixture(0),15,14).current());
        assertEquals(100.0,SwingIndicators.rsiPair(fixture(1),15,14).current());
        assertEquals(0.0,SwingIndicators.rsiPair(fixture(2),15,14).current());
        assertThrows(IllegalArgumentException.class,()->SwingIndicators.rsiPair(fixture(0),14,14));
        assertThrows(IllegalArgumentException.class,()->SwingIndicators.rsiPair(fixture(0),20,0));
    }
    private static final class CountedBars extends AbstractList<MarketCandle>{
        private final List<MarketCandle> bars;
        private int reads;
        CountedBars(List<MarketCandle> bars){this.bars=bars;}
        @Override public MarketCandle get(int index){reads++;return bars.get(index);}
        @Override public int size(){return bars.size();}
    }
    @Test void sharedPrefixReducesReadsWithoutChangingEitherValue(){
        var bars=fixture(4);
        var oldBars=new CountedBars(bars);
        var newBars=new CountedBars(bars);
        double prev=reference(oldBars,72,14),now=reference(oldBars,73,14);
        var pair=SwingIndicators.rsiPair(newBars,73,14);
        exact(prev,pair.previous(),"previous");
        exact(now,pair.current(),"current");
        assertEquals(290,oldBars.reads);
        assertEquals(146,newBars.reads);
    }
}
