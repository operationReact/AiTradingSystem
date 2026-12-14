package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayRocAccelerationResearchStrategyTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayRocAccelerationResearchStrategy strategy = new IntradayRocAccelerationResearchStrategy();

    @Test void freshAccelerationProducesDeterministicCandidate() {
        var bars = signal();
        var ctx = context(bars, 15);
        var result = strategy.evaluate(ctx).orElseThrow();
        assertEquals(result, strategy.evaluate(ctx).orElseThrow());
        assertEquals(strategy.name(), result.strategy());
        assertEquals(0, BigDecimal.valueOf(101).compareTo(result.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(99).compareTo(result.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(105).compareTo(result.suggestedTarget()));
        assertTrue(result.reasons().containsAll(List.of("POSITIVE_12_BAR_ROC_AT_LEAST_0_5_PERCENT",
                "FRESH_ROC_ACCELERATION_AT_LEAST_0_2_PP", "RISING_CLOSE", "RESEARCH_CANDIDATE_ONLY")));
        assertFalse(strategy.descriptor().shortCapable());
    }

    @Test void rocUsesTwelveBarLagAndIgnoresLaterPrices() {
        var bars = signal();
        bars.set(2, candle(2, "80", 1000));
        bars.add(candle(15, "500", 1000));
        assertEquals(0, new BigDecimal("0.2625").compareTo(
                IntradayRocAccelerationResearchStrategy.roc(bars, 14)));
    }

    @Test void weakPositiveRocAndNegativeRocAbstain() {
        var bars = flat(14);
        bars.add(candle(14, "100.4", 1000));
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
        bars.set(14, candle(14, "98", 1000));
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
    }

    @Test void deceleratingPositiveRocAndPersistentAccelerationAbstain() {
        var bars = flat(13);
        bars.add(candle(13, "101", 1000));
        bars.add(candle(14, "101.1", 1000));
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
        bars.set(14, candle(14, "103", 1000));
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
    }

    @Test void fallingComparisonBaseAloneCannotGenerateSignal() {
        var bars = flat(15);
        bars.set(2, candle(2, "98", 1000));
        assertTrue(IntradayRocAccelerationResearchStrategy.roc(bars, 14).compareTo(new BigDecimal("0.005")) > 0);
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
    }

    @Test void insufficientHistoryAndFlatPricesAbstain() {
        assertTrue(strategy.evaluate(context(flat(14), 14)).isEmpty());
        assertTrue(strategy.evaluate(context(flat(15), 15)).isEmpty());
    }

    @Test void staleAndIncompleteLatestBarAbstain() {
        var bars = signal();
        assertTrue(strategy.evaluate(context(bars, 16)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(15 * 300L - 1), bars)).isEmpty());
    }

    @Test void gapsAndDuplicatesAbstain() {
        var bars = signal();
        bars.add(candle(15, "102", 1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars, 16)).isEmpty());
        var duplicate = signal();
        duplicate.set(5, duplicate.get(4));
        assertTrue(strategy.evaluate(context(duplicate, 15)).isEmpty());
    }

    @Test void wrongInstrumentVenueAndIntervalAbstain() {
        var bars = signal();
        var at = OPEN.plusSeconds(15 * 300L);
        assertTrue(strategy.evaluate(new ScanContext(2L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "BSE", "FIVE_MINUTE", at, bars)).isEmpty());
        assertTrue(strategy.evaluate(new ScanContext(1L, "RELIANCE-EQ", "NSE", "ONE_MINUTE", at, bars)).isEmpty());
    }

    @Test void zeroVolumeAndMarketCloseAbstain() {
        var bars = signal();
        bars.set(0, candle(0, "100", 0));
        assertTrue(strategy.evaluate(context(bars, 15)).isEmpty());
        var close = flat(74);
        close.add(candle(74, "101", 1000));
        assertTrue(strategy.evaluate(context(close, 75)).isEmpty());
    }

    private static ArrayList<MarketCandle> signal() {
        var bars = flat(14);
        bars.add(candle(14, "101", 1000));
        return bars;
    }

    private static ArrayList<MarketCandle> flat(int count) {
        var bars = new ArrayList<MarketCandle>();
        for (int i = 0; i < count; i++) bars.add(candle(i, "100", 1000));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars, int elapsed) {
        return new ScanContext(1L, "RELIANCE-EQ", "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(elapsed * 300L), bars);
    }

    private static MarketCandle candle(int i, String price, long volume) {
        var p = new BigDecimal(price);
        var t = OPEN.plusSeconds(i * 300L);
        return new MarketCandle(i + 1L, 1L, "NSE", "RELIANCE-EQ", "2885", null,
                "FIVE_MINUTE", t, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p,
                volume, "TEST_FIXTURE", t.plusSeconds(300));
    }

    IntradayAllStrategyReferenceAuditTest.Case auditCase() {
        var bars = signal();
        var ctx = context(bars, 15);
        return new IntradayAllStrategyReferenceAuditTest.Case("STR-015",IntradayDirectionalResearchScanner.Direction.LONG,ctx,BigDecimal.valueOf(101),BigDecimal.valueOf(99),BigDecimal.valueOf(105));
    }
}
