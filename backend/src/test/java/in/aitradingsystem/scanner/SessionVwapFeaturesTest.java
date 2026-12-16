package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.candle;

class SessionVwapFeaturesTest {
    // Independent copy of the old session-anchored VWAP formula.
    private static BigDecimal reference(List<MarketCandle> bars,int end){
        BigDecimal weighted=BigDecimal.ZERO,volume=BigDecimal.ZERO;
        for(int i=0;i<=end;i++){
            var b=bars.get(i);var v=BigDecimal.valueOf(b.volume());
            weighted=weighted.add(b.high().add(b.low()).add(b.close()).multiply(v));
            volume=volume.add(v);
        }
        return weighted.divide(volume.multiply(BigDecimal.valueOf(3)),12,RoundingMode.HALF_UP);
    }
    private static List<MarketCandle> fixture(int kind){
        var random=new Random(6191L+kind);
        var result=new ArrayList<MarketCandle>();
        for(int i=0;i<75;i++){
            double price=switch(kind){
                case 0 -> 100;
                case 1 -> 100+i*.019;
                case 2 -> 100-i*.019;
                case 3 -> 100+Math.sin(i*.3)*8;
                case 4 -> 100+Math.sin(i*.3)*1e-10;
                default -> 100+random.nextDouble()*8;
            };
            long volume=kind==5?Long.MAX_VALUE-i:1+random.nextInt(100000);
            result.add(candle(i,price,price+1,price-1,price,volume));
        }
        return List.copyOf(result);
    }
    @Test void everyRequestedPrefixMatchesLegacyDecimalAndScale(){
        for(int kind=0;kind<6;kind++){
            var bars=fixture(kind);
            for(int end=0;end<bars.size();end++){
                int start=Math.max(0,end-3);
                var range=SessionVwapFeatures.range(bars,start,end);
                assertEquals(end-start+1,range.size());
                for(int i=start;i<=end;i++){
                    var expected=reference(bars,i);
                    assertEquals(expected,range.get(i-start));
                    assertEquals(expected,SessionVwapFeatures.at(bars,i));
                    assertEquals(expected,IntradayAnchoredVwapResearchStrategy.anchoredVwap(bars,i));
                    assertEquals(expected,IntradayVwapReclaimResearchStrategy.anchoredVwap(bars,i));
                }
                assertEquals(range,SessionVwapFeatures.range(bars.subList(0,end+1),start,end));
                if(end>0){
                    var p=reference(bars,end-1);var c=reference(bars,end);
                    var pair=SessionVwapFeatures.range(bars,end-1,end);
                    assertEquals(p.compareTo(c),pair.getFirst().compareTo(pair.getLast()));
                }
            }
        }
    }
    @Test void correctionsDoNotReuseStaleData(){
        var bars=fixture(3);
        var corrected=new ArrayList<>(bars);
        corrected.set(0,candle(0,120,121,119,120,500));
        assertNotEquals(SessionVwapFeatures.at(bars,73),SessionVwapFeatures.at(corrected,73));
        assertEquals(reference(corrected,73),SessionVwapFeatures.at(corrected,73));
        assertEquals(reference(bars,73),SessionVwapFeatures.at(bars,73));
    }
    private static final class CountedBars extends AbstractList<MarketCandle>{
        private final List<MarketCandle> bars;
        private int reads;
        CountedBars(List<MarketCandle> bars){this.bars=bars;}
        @Override public MarketCandle get(int index){reads++;return bars.get(index);}
        @Override public int size(){return bars.size();}
    }
    @Test void fourRequestedPrefixesShareOneTraversal(){
        var bars=fixture(3);
        var oldBars=new CountedBars(bars);
        var newBars=new CountedBars(bars);
        var expected=new ArrayList<BigDecimal>();
        for(int i=70;i<=73;i++)expected.add(reference(oldBars,i));
        assertEquals(expected,SessionVwapFeatures.range(newBars,70,73));
        assertEquals(290,oldBars.reads);
        assertEquals(74,newBars.reads);
    }
    @Test void invalidRangeAndZeroVolumeFailClosed(){
        var bars=fixture(0);
        assertThrows(IllegalArgumentException.class,()->SessionVwapFeatures.range(bars,-1,2));
        assertThrows(IllegalArgumentException.class,()->SessionVwapFeatures.range(bars,5,4));
        assertThrows(IllegalArgumentException.class,()->SessionVwapFeatures.range(bars,0,75));
        assertThrows(ArithmeticException.class,()->SessionVwapFeatures.at(List.of(candle(0,100,101,99,100,0)),0));
    }
}
