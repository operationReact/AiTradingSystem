package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayEmaPullbackResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayEmaPullbackResearchStrategy strategy = new IntradayEmaPullbackResearchStrategy();

    @Test void freshPullbackReclaimProducesDeterministicResearchCandidate() {
        var bars = reclaim();
        var ctx = context(bars, 52);
        var result = strategy.evaluate(ctx).orElseThrow();
        assertEquals(result, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), result.strategy());
        assertEquals(0, BigDecimal.valueOf(151).compareTo(result.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(134).compareTo(result.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(185).compareTo(result.suggestedTarget()));
        assertTrue(result.reasons().containsAll(List.of("PERSISTENT_EMA20_ABOVE_EMA50",
                "FRESH_CLOSE_RECLAIM_ABOVE_EMA20", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void insufficientHistoryAndFlatMarketAbstain() {
        assertTrue(strategy.evaluate(context(reclaim().subList(0, 51), 51)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(52), 52)).isEmpty());
    }

    @Test void noPullbackAndNoReclaimAbstain() {
        var noPullback = reclaim();
        noPullback.set(50, candle(50, BigDecimal.valueOf(150)));
        assertTrue(strategy.evaluate(context(noPullback, 52)).isEmpty());
        var noReclaim = reclaim();
        noReclaim.set(51, candle(51, BigDecimal.valueOf(136)));
        assertTrue(strategy.evaluate(context(noReclaim, 52)).isEmpty());
    }

    @Test void bearishRegimeRejectsRecovery() {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 50; i++) bars.add(candle(i, BigDecimal.valueOf(200 - i)));
        bars.add(candle(50, BigDecimal.valueOf(150)));
        bars.add(candle(51, BigDecimal.valueOf(165)));
        assertTrue(strategy.evaluate(context(bars, 52)).isEmpty());
    }

    @Test void ongoingUptrendDoesNotRepeatSignal() {
        var bars = reclaim();
        bars.add(candle(52, BigDecimal.valueOf(152)));
        assertTrue(strategy.evaluate(context(bars, 53)).isEmpty());
    }

    @Test void incompleteAndStaleLatestCandleAbstain() {
        var bars = reclaim();
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(52 * 300L - 1), bars)).isEmpty());
        assertTrue(strategy.evaluate(context(bars, 53)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = reclaim();
        bars.add(candle(52, BigDecimal.valueOf(152)));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 53)).isEmpty());
        var duplicates = reclaim();
        duplicates.set(5, duplicates.get(4));
        assertTrue(strategy.evaluate(context(duplicates, 52)).isEmpty());
    }

    @Test void unsupportedVenueIntervalAndInstrumentAbstain() {
        var bars = reclaim();
        var at = OPEN.plusSeconds(52 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
    }

    @Test void closeAndZeroVolumeAbstain() {
        assertTrue(strategy.evaluate(context(flat(75), 75)).isEmpty());
        var bars = reclaim();
        var b = bars.getLast();
        bars.set(51, new MarketCandle(b.id(), b.instrumentId(), b.exchange(), b.tradingSymbol(),
                b.symbolToken(), b.catalogueVersion(), b.interval(), b.candleTime(), b.open(),
                b.high(), b.low(), b.close(), 0, b.source(), b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars, 52)).isEmpty());
    }

    private static ArrayList<MarketCandle> reclaim() {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < 50; i++) bars.add(candle(i, BigDecimal.valueOf(100 + i)));
        bars.add(candle(50, BigDecimal.valueOf(135)));
        bars.add(candle(51, BigDecimal.valueOf(151)));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsedBars) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsedBars * 300L), bars);
    }

    private static ArrayList<MarketCandle> flat(int count) {
        var result = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) result.add(candle(i, BigDecimal.valueOf(100)));
        return result;
    }

    private static MarketCandle candle(int i, BigDecimal p) {
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                1000, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = reclaim();
        var ctx = context(bars, 52);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-010",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(151),BigDecimal.valueOf(134),BigDecimal.valueOf(185));
    }
}
