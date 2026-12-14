package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayStochasticMomentumResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayStochasticMomentumResearchStrategy strategy = new IntradayStochasticMomentumResearchStrategy();

    @Test void freshBullishCrossProducesDeterministicCandidate() {
        var bars = signal(104);
        var ctx = context(bars, 22);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(104).compareTo(candidate.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(90).compareTo(candidate.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(132).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_STOCH_K_CROSS_ABOVE_D",
                "STOCH_K_BETWEEN_50_AND_80", "CLOSE_ABOVE_20_BAR_SMA", "RISING_CLOSE",
                "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void oscillatorUsesCompletedWindowAndKnownValues() {
        var bars = signal(104);
        assertEquals(70.0, SwingRuleIndicators.stochK(bars, 21, 14), 1e-9);
        assertEquals(170.0 / 3, SwingRuleIndicators.stochD(bars, 21, 14, 3), 1e-9);
        bars.add(candle(22, 109, 1000));
        assertEquals(70.0, SwingRuleIndicators.stochK(bars, 21, 14), 1e-9);
    }

    @Test void overboughtAndWeakCrossesAbstain() {
        var overbought = signal(108);
        assertEquals(90.0, SwingRuleIndicators.stochK(overbought,21,14), 1e-9);
        assertTrue(strategy.evaluate(context(overbought,22)).isEmpty());
        var weak = flat(21,96);
        weak.add(candle(21,98,1000));
        assertEquals(40.0, SwingRuleIndicators.stochK(weak,21,14), 1e-9);
        assertTrue(strategy.evaluate(context(weak,22)).isEmpty());
    }

    @Test void crossBelowMovingAverageAbstains() {
        var bars = flat(21,106);
        bars.set(19,candle(19,96,1000));
        bars.set(20,candle(20,96,1000));
        bars.add(candle(21,102,1000));
        assertTrue(SwingRuleIndicators.stochK(bars,21,14) > SwingRuleIndicators.stochD(bars,21,14,3));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatMarketAbstain() {
        assertTrue(strategy.evaluate(context(flat(21,100),21)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(22,100),22)).isEmpty());
    }

    @Test void sustainedCrossoverDoesNotRepeatSignal() {
        var bars = signal(104);
        bars.add(candle(22,105,1000));
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars = signal(104);
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(22*300L-1),bars)).isEmpty());
        bars.add(candle(22,105,1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,23)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars = signal(104);
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
        bars = signal(104);
        bars.set(0,candle(0,100,0));
        assertTrue(strategy.evaluate(context(bars,22)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars = signal(104);
        var at=OPEN.plusSeconds(22*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    @Test void marketCloseAbstains() {
        var bars=flat(74,100);
        bars.add(candle(74,104,1000));
        assertTrue(strategy.evaluate(context(bars,75)).isEmpty());
    }

    private static ArrayList<MarketCandle> signal(long price) {
        var bars=flat(21,100);
        bars.add(candle(21,price,1000));
        return bars;
    }

    private static ArrayList<MarketCandle> flat(int count,long price) {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<count;i++) bars.add(candle(i,price,1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,long price,long volume) {
        var p=BigDecimal.valueOf(price);
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,
                "FIVE_MINUTE",t,p,BigDecimal.valueOf(110),BigDecimal.valueOf(90),p,
                volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = signal(104);
        var ctx = context(bars, 22);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-018",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(104),BigDecimal.valueOf(90),BigDecimal.valueOf(132));
    }
}
