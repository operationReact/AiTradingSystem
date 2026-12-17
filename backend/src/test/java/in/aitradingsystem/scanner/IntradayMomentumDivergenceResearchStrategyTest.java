package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMomentumDivergenceResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMomentumDivergenceResearchStrategy strategy = new IntradayMomentumDivergenceResearchStrategy();

    @Test void confirmedBullishDivergenceProducesDeterministicCandidate() {
        var bars = setup();
        var ctx = context(bars,28);
        var result = strategy.evaluate(ctx).orElseThrow();
        assertEquals(result,strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(),result.strategy());
        assertEquals(0,BigDecimal.valueOf(109).compareTo(result.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(100).compareTo(result.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(127).compareTo(result.suggestedTarget()));
        assertTrue(result.reasons().containsAll(List.of("CONFIRMED_PRICE_LOWER_LOW",
                "RSI14_HIGHER_LOW_AT_LEAST_3_POINTS","FRESH_CLOSE_ABOVE_PIVOT_CONFIRMATION_RANGE",
                "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void lowerPriceAndLowerRsiRejectsDivergence() {
        var bars = new ArrayList<MarketCandle>();
        long[] prices={100,101,102,103,104,105,106,107,108,109,110,111,112,113,114,115,
                110,105,102,106,110,112,100,90,80,84,86,89};
        for(int i=0;i<prices.length;i++) bars.add(candle(i,prices[i],1000));
        assertTrue(SwingIndicators.rsi(bars,24,14)<SwingIndicators.rsi(bars,18,14));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
    }

    @Test void higherOrEqualPriceLowAbstains() {
        for(long price:new long[]{102,103}) {
            var bars=setup();
            bars.set(24,candle(24,price,1000));
            assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
        }
    }

    @Test void signalCannotConfirmItsOwnPivot() {
        var bars=setup();
        bars.set(26,candle(26,109,1000));
        bars.removeLast();
        assertTrue(strategy.evaluate(context(bars,27)).isEmpty());
    }

    @Test void wickOnlyBreakoutOrUndercutAbstains() {
        var bars=setup();
        var b=candle(27,107,1000);
        bars.set(27,new MarketCandle(b.id(),b.instrumentId(),b.exchange(),b.tradingSymbol(),
                b.symbolToken(),b.catalogueVersion(),b.interval(),b.candleTime(),b.open(),
                BigDecimal.valueOf(112),b.low(),b.close(),b.volume(),b.source(),b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
        bars=setup();
        b=bars.getLast();
        bars.set(27,new MarketCandle(b.id(),b.instrumentId(),b.exchange(),b.tradingSymbol(),
                b.symbolToken(),b.catalogueVersion(),b.interval(),b.candleTime(),b.open(),
                b.high(),BigDecimal.valueOf(99),b.close(),b.volume(),b.source(),b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
    }

    @Test void sustainedBreakoutDoesNotRepeatSignal() {
        var bars=setup();
        bars.add(candle(28,110,1000));
        assertTrue(strategy.evaluate(context(bars,29)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatPricesAbstain() {
        assertTrue(strategy.evaluate(context(setup().subList(0,23),23)).isEmpty());
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<28;i++) bars.add(candle(i,100,1000));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
    }

    @Test void staleIncompleteAndMissingBarsAbstain() {
        var bars=setup();
        assertTrue(strategy.evaluate(context(bars,29)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(28*300L-1),bars)).isEmpty());
        bars.add(candle(28,110,1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,29)).isEmpty());
    }

    @Test void duplicateAndZeroVolumeAbstain() {
        var bars=setup();
        bars.set(5,bars.get(4));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
        bars=setup();
        bars.set(0,candle(0,120,0));
        assertTrue(strategy.evaluate(context(bars,28)).isEmpty());
    }

    @Test void wrongInstrumentVenueAndIntervalAbstain() {
        var bars=setup();
        var at=OPEN.plusSeconds(28*300L);
        assertTrue(strategy.evaluate(new ScanContext(2L,"RELIANCE-EQ","NSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","BSE","FIVE_MINUTE",at,bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L,"RELIANCE-EQ","NSE","ONE_MINUTE",at,bars)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<19;i++) bars.add(candle(i,120-i,1000));
        long[] tail={106,110,112,109,105,101,104,106,109};
        for(int i=0;i<tail.length;i++) bars.add(candle(i+19,tail[i],1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(int i,long price,long volume) {
        var p=BigDecimal.valueOf(price);
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,
                "FIVE_MINUTE",t,p,p.add(BigDecimal.ONE),p.subtract(BigDecimal.ONE),p,
                volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = setup();
        var ctx = context(bars,28);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-019",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(109),BigDecimal.valueOf(100),BigDecimal.valueOf(127));
    }
}
