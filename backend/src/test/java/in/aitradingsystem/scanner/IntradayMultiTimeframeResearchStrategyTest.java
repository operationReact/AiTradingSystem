package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMultiTimeframeResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMultiTimeframeResearchStrategy strategy = new IntradayMultiTimeframeResearchStrategy();

    @Test void alignedFreshCrossProducesDeterministicCandidate() {
        var bars = signal(true);
        var context = context(bars, 35);
        var candidate = strategy.evaluate(context).orElseThrow();
        assertEquals(candidate, strategy.evaluate(context).orElseThrow());
        assertEquals(strategy.name(), candidate.strategy());
        assertEquals(0, BigDecimal.valueOf(130).compareTo(candidate.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(120).compareTo(candidate.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(150).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("FRESH_5M_SMA5_ABOVE_SMA10",
                "COMPLETED_15M_SMA3_ABOVE_SMA8", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void bearishHigherTimeframeRejectsLowerTimeframeCross() {
        assertTrue(strategy.evaluate(context(signal(false), 35)).isEmpty());
    }

    @Test void incompleteHigherTimeframeNeverLeaksIntoConfirmation() {
        var bars = signal(true);
        var before = IntradayMultiTimeframeResearchStrategy.completedHigherCloses(bars.subList(0, 33));
        assertEquals(11, before.size());
        assertEquals(before, IntradayMultiTimeframeResearchStrategy.completedHigherCloses(bars));
        bars.add(candle(35, 140));
        var completed = IntradayMultiTimeframeResearchStrategy.completedHigherCloses(bars);
        assertEquals(12, completed.size());
        assertEquals(BigDecimal.valueOf(140), completed.getLast());
    }

    @Test void insufficientHistoryAndFlatPricesAbstain() {
        var bars = flat(23);
        assertTrue(strategy.evaluate(context(bars, 23)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(35), 35)).isEmpty());
    }

    @Test void ongoingAlignmentDoesNotRepeatSignal() {
        var bars = signal(true);
        bars.add(candle(35, 131));
        assertTrue(strategy.evaluate(context(bars, 36)).isEmpty());
    }

    @Test void staleAndIncompleteLatestBarAbstain() {
        var bars = signal(true);
        assertTrue(strategy.evaluate(context(bars, 36)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(35 * 300L - 1), bars)).isEmpty());
    }

    @Test void missingAndDuplicateBarsAbstain() {
        var bars = signal(true);
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 35)).isEmpty());
        var duplicate = signal(true);
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 35)).isEmpty());
    }

    @Test void wrongInstrumentVenueAndIntervalAbstain() {
        var bars = signal(true);
        var at = OPEN.plusSeconds(35 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = signal(true);
        var b = bars.getLast();
        bars.set(34, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(), b.high(),
                b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 35)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(75), 75)).isEmpty());
    }

    private static ArrayList<MarketCandle> signal(boolean bullish) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 24; i++) bars.add(candle(i, bullish ? 100 + i : 150 - i));
        for (int i = 24; i < 34; i++) bars.add(candle(i, bullish ? 121 : 129));
        bars.add(candle(34, bullish ? 130 : 138));
        return bars;
    }

    private static ArrayList<MarketCandle> flat(int count) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) bars.add(candle(i, 100));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static MarketCandle candle(int i, long price) {
        var p = BigDecimal.valueOf(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = signal(true);
        var context = context(bars, 35);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-009",IntradayDirectionalResearchScanner.Direction.LONG,context,BigDecimal.valueOf(130),BigDecimal.valueOf(120),BigDecimal.valueOf(150));
    }
}
