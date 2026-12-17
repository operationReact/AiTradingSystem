package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.LONG;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class IntradayMacdNumericReferenceTest {
    private static final double EPS=1e-9;
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    @Test void linearPriceRampHasAnalyticallyKnownMacdAndSignal(){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<60;i++)bars.add(normal(i,100+0.5*i,1000));
        // SMA-seeded EMA of a linear ramp has lag (period-1)/2 bars.
        // Difference of the 12 and 26 period lags is 7 bars, hence MACD=3.5.
        for(int i=33;i<60;i++){
            assertEquals(3.5,SwingIndicators.macdLine(bars,i,12,26),EPS);
            assertEquals(3.5,SwingIndicators.macdSignal(bars,i,12,26,9),EPS);
        }
    }

    @Test void aboveZeroCrossMatchesNumericReferenceAndOnlyTrendRuleFires(){
        var bars=flat(58);
        bars.add(normal(58,98,1000));
        bars.add(normal(59,105,1000));
        assertReference(bars,-0.15954415954415424,-0.03190883190883085,
                0.27567958052289043,0.02960885057751341);
        assertEquals(OBSERVATION,scanner.evaluate("STR-005",LONG,ctx(bars)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-016",LONG,ctx(bars)).status());
    }

    @Test void belowZeroRecoveryMatchesNumericReferenceAndOnlySignalRuleFires(){
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<59;i++)bars.add(normal(i,150-0.012*i*i,1000));
        bars.add(normal(59,118.632,1000));
        assertReference(bars,-6.742388759003816,-6.120022593037184,
                -6.072568270658081,-6.110531728561364);
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-005",LONG,ctx(bars)).status());
        assertEquals(OBSERVATION,scanner.evaluate("STR-016",LONG,ctx(bars)).status());
    }

    private static void assertReference(ArrayList<MarketCandle> bars,double priorLine,
            double priorSignal,double line,double signal){
        // Reference values generated independently using SMA seeds and
        // E_next = E_previous + alpha*(price-E_previous), then EMA9 of MACD.
        assertEquals(priorLine,SwingIndicators.macdLine(bars,58,12,26),EPS);
        assertEquals(priorSignal,SwingIndicators.macdSignal(bars,58,12,26,9),EPS);
        assertEquals(line,SwingIndicators.macdLine(bars,59,12,26),EPS);
        assertEquals(signal,SwingIndicators.macdSignal(bars,59,12,26,9),EPS);
    }
}
