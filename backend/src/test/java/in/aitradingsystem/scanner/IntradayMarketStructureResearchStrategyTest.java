package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMarketStructureResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMarketStructureResearchStrategy strategy = new IntradayMarketStructureResearchStrategy();

    @Test void confirmedHigherHighsAndLowsProduceFreshBreakout() {
        var bars = setup();
        var ctx = context(bars, 21);
        var candidate = strategy.evaluate(ctx).orElseThrow();
        assertEquals(candidate, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(118).compareTo(candidate.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(99).compareTo(candidate.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(156).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("CONFIRMED_HIGHER_HIGHS",
                "CONFIRMED_HIGHER_LOWS", "FRESH_CLOSE_ABOVE_SWING_HIGH", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void lowerHighOrLowerLowRejectsBreakout() {
        var lowerHigh = setup();
        lowerHigh.set(12, candle(12, 109, 1000));
        assertTrue(strategy.evaluate(context(lowerHigh, 21)).isEmpty());
        var lowerLow = setup();
        lowerLow.set(16, candle(16, 94, 1000));
        assertTrue(strategy.evaluate(context(lowerLow, 21)).isEmpty());
    }

    @Test void signalBarCannotConfirmItsOwnPriorPivot() {
        var bars = setup();
        // Keep the decline monotonic: otherwise bar 15 becomes a separate confirmed higher low.
        bars.set(16, candle(16, 103, 1000));
        bars.set(17, candle(17, 102, 1000));
        bars.set(18, candle(18, 100, 1000));
        bars.set(19, candle(19, 104, 1000));
        assertTrue(strategy.evaluate(context(bars, 21)).isEmpty());
        // Once bar 20 confirms the low without breaking resistance, bar 21 may signal.
        bars.set(20, candle(20, 106, 1000));
        bars.add(candle(21, 118, 1000));
        var signal = strategy.evaluate(context(bars, 22)).orElseThrow();
        assertEquals(0, BigDecimal.valueOf(99).compareTo(signal.suggestedStop()));
    }

    @Test void equalHighAndIntrabarOnlyBreakoutAbstain() {
        var equal = setup();
        equal.set(20, candle(20, 116, 1000));
        assertTrue(strategy.evaluate(context(equal, 21)).isEmpty());
        var wick = setup();
        var b = candle(20, 115, 1000);
        wick.set(20, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                BigDecimal.valueOf(125), b.low(), b.close(), b.volume(), b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(wick, 21)).isEmpty());
    }

    @Test void ongoingBreakoutDoesNotRepeatSignal() {
        var bars = setup();
        bars.add(candle(21, 120, 1000));
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatMarketAbstain() {
        assertTrue(strategy.evaluate(context(setup().subList(0, 20), 20)).isEmpty());
        var flat = new ArrayList<MarketCandle>();
        for (int i = 0; i < 21; i++) flat.add(candle(i, 100, 1000));
        assertTrue(strategy.evaluate(context(flat, 21)).isEmpty());
    }

    @Test void staleAndIncompleteLatestCandleAbstain() {
        var bars = setup();
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(21 * 300L - 1), bars)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = setup();
        bars.add(candle(21, 120, 1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 22)).isEmpty());
        var duplicate = setup();
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 21)).isEmpty());
    }

    @Test void wrongVenueIntervalAndInstrumentAbstain() {
        var bars = setup();
        var at = OPEN.plusSeconds(21 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = setup();
        bars.set(0, candle(0, 100, 0));
        assertTrue(strategy.evaluate(context(bars, 21)).isEmpty());
        var close = new ArrayList<MarketCandle>();
        for (int i = 0; i < 75; i++) close.add(candle(i, 100, 1000));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
    }

    private static ArrayList<MarketCandle> setup() {
        long[] prices = {100,101,103,105,110,106,104,100,95,99,103,108,115,110,107,104,100,104,106,108,118};
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < prices.length; i++) bars.add(candle(i, prices[i], 1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static MarketCandle candle(int i, long price, long volume) {
        var p = BigDecimal.valueOf(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                volume, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = setup();
        var ctx = context(bars, 21);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-012",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(118),BigDecimal.valueOf(99),BigDecimal.valueOf(156));
    }
}
