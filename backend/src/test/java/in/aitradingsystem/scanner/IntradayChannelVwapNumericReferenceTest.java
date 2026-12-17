package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.LONG;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class IntradayChannelVwapNumericReferenceTest {
    private static final double EPS=1e-8;
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    @Test void donchianVariantsUsePriorChannelAndDistinctFilters(){
        var bars=flat(50);
        bars.add(normal(50,103,1500));
        assertEquals(0,BigDecimal.valueOf(101).compareTo(IndicatorMath.highestHigh(bars,30,50)));
        assertEquals(100.06,SwingIndicators.sma(bars,50,50),EPS);
        var trend=scanner.evaluate("STR-008",LONG,ctx(bars)).signal().orElseThrow();
        var volume=scanner.evaluate("STR-025",LONG,ctx(bars)).signal().orElseThrow();
        assertEquals(0,BigDecimal.valueOf(99).compareTo(trend.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(111).compareTo(trend.hypotheticalTarget()));
        assertEquals(0,BigDecimal.valueOf(101).compareTo(volume.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(107).compareTo(volume.hypotheticalTarget()));
        bars.set(50,normal(50,103,1499));
        assertEquals(OBSERVATION,scanner.evaluate("STR-008",LONG,ctx(bars)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-025",LONG,ctx(bars)).status());
        bars.set(50,normal(50,101,1500));
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-008",LONG,ctx(bars)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-025",LONG,ctx(bars)).status());
    }

    @Test void bollingerRecoveryUsesPopulationDeviationAndMeanTarget(){
        var bars=flat(19);
        bars.add(candle(19,90,91,90,90,1000));
        bars.add(candle(20,92,95,92,94.5,1000));
        // Previous window: 19 closes at 100 and one at 90.
        assertEquals(99.5,SwingIndicators.sma(bars,19,20),EPS);
        assertEquals(Math.sqrt(4.75),SwingIndicators.stdDev(bars,19,20),EPS);
        // Current window: 18 closes at 100, one at 90 and one at 94.5.
        assertEquals(99.225,SwingIndicators.sma(bars,20,20),EPS);
        assertEquals(2.431434761617099,SwingIndicators.stdDev(bars,20,20),EPS);
        var signal=scanner.evaluate("STR-038",LONG,ctx(bars)).signal().orElseThrow();
        assertEquals(0,BigDecimal.valueOf(90).compareTo(signal.invalidationPrice()));
        assertEquals(0,new BigDecimal("99.22").compareTo(signal.hypotheticalTarget()));
        bars.set(20,candle(20,92,95,92,94,1000));
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-038",LONG,ctx(bars)).status());
    }

    @Test void vwapReclaimUsesSessionTypicalPriceAndPriorHigh(){
        var bars=flat(8);
        bars.set(0,candle(0,100,110,99,100,1000));
        for(int i=8;i<11;i++)bars.add(normal(i,99,1000));
        bars.add(candle(11,99,101.3,99,100.3,1000));
        assertEquals(100.01666666666667,
                IntradayVwapReclaimResearchStrategy.anchoredVwap(bars,11).doubleValue(),EPS);
        var signal=scanner.evaluate("STR-039",LONG,ctx(bars)).signal().orElseThrow();
        assertEquals(0,BigDecimal.valueOf(98).compareTo(signal.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(110).compareTo(signal.hypotheticalTarget()));
        bars.set(11,candle(11,99,101.3,99,100.3,999));
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-039",LONG,ctx(bars)).status());
    }
}
