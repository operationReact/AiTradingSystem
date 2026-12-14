package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.LONG;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class IntradayTrendIndicatorNumericReferenceTest {
    private static final double EPS=1e-8;
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    @Test void supertrendFlipMatchesHandCalculatedWilderAtrAndBands(){
        var bars=flat(38);
        bars.add(normal(38,90,1000));
        bars.add(normal(39,110,1000));
        // Flat range 2; downward gap TR 11 -> ATR 2.9; upward gap TR 21 -> ATR 4.71.
        // Downtrend upper band 90+3*2.9=98.7; new uptrend lower band 110-3*4.71=95.87.
        assertEquals(2.9,SwingIndicators.atr(bars,38,10),EPS);
        assertEquals(4.71,SwingIndicators.atr(bars,39,10),EPS);
        assertArrayEquals(new double[]{98.7,-1},SwingRuleIndicators.superTrend(bars,38,10,3),EPS);
        assertArrayEquals(new double[]{95.87,1},SwingRuleIndicators.superTrend(bars,39,10,3),EPS);
        assertEquals(OBSERVATION,scanner.evaluate("STR-003",LONG,ctx(bars)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-003",LONG,ctx(flat(40))).status());
    }

    @Test void adxDirectionCrossMatchesHandCalculatedWilderSmoothing(){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<29;i++)bars.add(normal(i,150-i,1000));
        bars.add(normal(29,137,1000));
        // Prior smoothed TR=28, minus DM=14, plus DM=0, ADX=100.
        // Last bar TR=16, plus DM=15, minus DM=0.
        // Updated smoothed sums: TR=42, plus DM=15, minus DM=13.
        assertArrayEquals(new double[]{0,50,100},SwingRuleIndicators.adxDi(bars,28,14),EPS);
        double dx=100.0*2/28;
        assertArrayEquals(new double[]{100.0*15/42,100.0*13/42,(1300+dx)/14},
                SwingRuleIndicators.adxDi(bars,29,14),EPS);
        assertEquals(OBSERVATION,scanner.evaluate("STR-004",LONG,ctx(bars)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-004",LONG,ctx(flat(30))).status());
    }

    @Test void rsiMomentumCrossMatchesIndependentWilderReference(){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<29;i++)bars.add(normal(i,100+i%2,1000));
        bars.add(normal(29,102,1000));
        // Wilder gain/loss seeds both 0.5 after 14 alternating changes.
        // Reference recursion independently calculated for the remaining changes.
        assertEquals(50.0,SwingIndicators.rsi(bars,14,14),EPS);
        assertEquals(48.804324648555294,SwingIndicators.rsi(bars,28,14),EPS);
        assertEquals(55.63041469541459,SwingIndicators.rsi(bars,29,14),EPS);
        assertEquals(100.55,SwingIndicators.sma(bars,29,20),EPS);
        assertEquals(OBSERVATION,scanner.evaluate("STR-013",LONG,ctx(bars)).status());
        bars.set(29,normal(29,100,1000));
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-013",LONG,ctx(bars)).status());
    }
}
