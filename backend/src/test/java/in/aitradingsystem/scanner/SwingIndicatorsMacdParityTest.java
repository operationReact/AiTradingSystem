package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.candle;

class SwingIndicatorsMacdParityTest {
    // Independent copy of the pre-optimization arithmetic, not a call to the new helper.
    private static double referenceEma(List<MarketCandle> bars,int end,int period) {
        if(period<=0 || end<period-1) throw new IllegalArgumentException("insufficient bars for ema");
        double k=2.0/(period+1.0);
        double seed=0.0;
        for(int i=0;i<period;i++) seed+=bars.get(i).close().doubleValue();
        double ema=seed/period;
        for(int i=period;i<=end;i++) ema=bars.get(i).close().doubleValue()*k+ema*(1.0-k);
        return ema;
    }
    private static double referenceLine(List<MarketCandle> bars,int end,int fast,int slow) {
        return referenceEma(bars,end,fast)-referenceEma(bars,end,slow);
    }
    private static double referenceSignal(List<MarketCandle> bars,int end,int fast,int slow,int period) {
        int first=slow-1;
        if(end-first+1<period) throw new IllegalArgumentException("insufficient bars for macd signal");
        double k=2.0/(period+1.0);
        double seed=0.0;
        for(int j=0;j<period;j++) seed+=referenceLine(bars,first+j,fast,slow);
        double signal=seed/period;
        for(int idx=first+period;idx<=end;idx++)
            signal=referenceLine(bars,idx,fast,slow)*k+signal*(1.0-k);
        return signal;
    }
    private static List<MarketCandle> fixture(int kind,int size) {
        var bars=new ArrayList<MarketCandle>();
        var random=new Random(6137L+kind);
        double previous=100;
        for(int i=0;i<size;i++){
            double close=switch(kind){
                case 0 -> 100;
                case 1 -> 100+i*.017;
                case 2 -> 100-i*.019;
                case 3 -> 100+Math.sin(i*.34)*7;
                case 4 -> previous+(random.nextDouble()-.5)*.8;
                case 5 -> 100+Math.sin(i*.42)*1e-10;
                case 6 -> i%2==0?100.000001:99.999999;
                default -> 100+random.nextDouble()*15;
            };
            bars.add(candle(i,close,close+1,close-1,close,1000));
            previous=close;
        }
        return List.copyOf(bars);
    }
    private static void exact(double expected,double actual,String label){
        assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual),label);
    }
    @Test void optimizedSignalIsBitIdenticalAtEveryEligiblePrefix(){
        for(int kind=0;kind<8;kind++){
            var bars=fixture(kind,75);
            for(int[] p:new int[][]{{12,26,9},{5,13,4},{1,1,1},{10,10,3},{8,21,9},{3,20,1}}){
                for(int end=p[1]+p[2]-2;end<bars.size();end++){
                    String label=kind+":"+java.util.Arrays.toString(p)+":"+end;
                    exact(referenceLine(bars,end,p[0],p[1]),SwingIndicators.macdLine(bars,end,p[0],p[1]),label);
                    double expected=referenceSignal(bars,end,p[0],p[1],p[2]);
                    double actual=SwingIndicators.macdSignal(bars,end,p[0],p[1],p[2]);
                    exact(expected,actual,label);
                    // A later candle in the list must not influence the requested prefix.
                    exact(actual,SwingIndicators.macdSignal(bars.subList(0,end+1),end,p[0],p[1],p[2]),label);
                    if(end>p[1]+p[2]-2){
                        double prevLine=referenceLine(bars,end-1,p[0],p[1]);
                        double line=referenceLine(bars,end,p[0],p[1]);
                        double prev=referenceSignal(bars,end-1,p[0],p[1],p[2]);
                        double now=SwingIndicators.macdSignal(bars,end-1,p[0],p[1],p[2]);
                        assertEquals(prevLine<=prev && line>expected && line>0,
                                     prevLine<=now && line>actual && line>0,label);
                        assertEquals(prevLine>=prev && line<expected,
                                     prevLine>=now && line<actual,label);
                    }
                }
            }
        }
    }
    @Test void insufficientWarmupAndInvalidFastPeriodStillFail(){
        var bars=fixture(0,75);
        assertThrows(IllegalArgumentException.class,()->SwingIndicators.macdSignal(bars,32,12,26,9));
        assertThrows(IllegalArgumentException.class,()->SwingIndicators.macdSignal(bars,73,0,26,9));
        assertThrows(IllegalArgumentException.class,()->SwingIndicators.macdSignal(bars,73,27,26,9));
    }
    private static final class CountedBars extends AbstractList<MarketCandle>{
        private final List<MarketCandle> bars;
        private int reads;
        CountedBars(List<MarketCandle> bars){this.bars=bars;}
        @Override public MarketCandle get(int index){reads++;return bars.get(index);}
        @Override public int size(){return bars.size();}
    }
    @Test void prefixReuseReducesCandleReadsWithoutChangingResult(){
        var bars=fixture(4,75);
        var oldBars=new CountedBars(bars);
        var newBars=new CountedBars(bars);
        exact(referenceSignal(oldBars,73,12,26,9),SwingIndicators.macdSignal(newBars,73,12,26,9),"MACD");
        assertEquals(4900,oldBars.reads);
        assertEquals(100,newBars.reads);
        assertTrue(newBars.reads*40<oldBars.reads);
    }
}
