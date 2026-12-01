package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SmaBacktestEngineTest {
    private final SmaBacktestEngine engine = new SmaBacktestEngine();

    @Test
    void rejectsInsufficientCandleHistory() {
        var config = config();
        assertThrows(IllegalArgumentException.class, () -> engine.run(candles(3), config));
    }

    @Test
    void rejectsUnsortedOrDuplicateCandles() {
        List<MarketCandle> items = new ArrayList<>(candles(24));
        MarketCandle first = items.getFirst();
        items.set(1, new MarketCandle(
            items.get(1).id(), items.get(1).instrumentId(), items.get(1).exchange(),
            items.get(1).tradingSymbol(), items.get(1).symbolToken(), items.get(1).catalogueVersion(),
            items.get(1).interval(), first.candleTime(), items.get(1).open(), items.get(1).high(),
            items.get(1).low(), items.get(1).close(), items.get(1).volume(), items.get(1).source(),
            items.get(1).fetchedAt()));
        assertThrows(IllegalArgumentException.class, () -> engine.run(items, config()));
    }

    @Test
    void producesDeterministicResultOnIdenticalInput() {
        List<MarketCandle> history = candles(80);
        BacktestEngineResult first = engine.run(history, config());
        BacktestEngineResult second = engine.run(history, config());

        assertEquals(first, second);
        assertEquals(history.size(), first.candlesEvaluated());
        assertEquals(first.tradeCount(), first.trades().size());
        assertEquals(first.netPnl(), first.finalEquity().subtract(new BigDecimal("100000.00")).setScale(2));
    }

    @Test
    void holdoutModeUsesEarlierCandlesOnlyForWarmupAndNeverOpensTrainingTrades() {
        List<MarketCandle> history = candles(100);
        Instant holdoutStart = history.get(70).candleTime();
        var result = engine.run(history, config(), holdoutStart);

        assertEquals(30, result.candlesEvaluated());
        assertEquals(history.stream().filter(c -> !c.candleTime().isBefore(holdoutStart)).count(),
            result.candlesEvaluated());
        assertEquals(result.tradeCount(), result.trades().size());
        result.trades().forEach(trade ->
            org.junit.jupiter.api.Assertions.assertFalse(trade.entryAt().isBefore(holdoutStart)));
    }

    @Test
    void holdoutModeRequiresWarmupAndEvaluationCandlesOnBothSidesOfBoundary() {
        List<MarketCandle> history = candles(20);
        assertThrows(IllegalArgumentException.class,
            () -> engine.run(history, config(), history.getFirst().candleTime()));
        assertThrows(IllegalArgumentException.class,
            () -> engine.run(history, config(), Instant.parse("2025-12-31T00:00:00Z")));
    }

    @Test
    void intradaySquaresOffAtObservedCutoffWithoutChangingDailyMode() {
        var bars = lateSession();
        bars.add(at(8, "2026-01-01T09:45:00Z", "106", "106.1"));
        var intraday = engine.runIntraday(bars, config(), null, java.time.LocalTime.of(15, 15));
        assertEquals(1, intraday.tradeCount());
        assertEquals("AUTO_SQUARE_OFF", intraday.trades().getFirst().exitReason());
        assertEquals(bars.getLast().candleTime(), intraday.trades().getFirst().exitAt());
        assertEquals("END_OF_PERIOD", engine.run(bars, config()).trades().getFirst().exitReason());
    }

    @Test
    void intradayMissingExitFailsInsteadOfUsingNextSessionOrArbitraryWindowEnd() {
        var bars = lateSession();
        var cutoff = java.time.LocalTime.of(15, 15);
        var missing = assertThrows(BacktestException.class,
            () -> engine.runIntraday(bars, config(), null, cutoff));
        assertEquals("SESSION_EXIT_DATA_MISSING", missing.code());
        bars.add(at(8, "2026-01-02T03:45:00Z", "120", "120.1"));
        assertEquals("SESSION_EXIT_DATA_MISSING", assertThrows(BacktestException.class,
            () -> engine.runIntraday(bars, config(), null, cutoff)).code());
    }

    @Test
    void intradayDoesNotExecutePreviousSessionSignal() {
        var bars = lateSession();
        bars.removeLast();
        bars.add(at(7, "2026-01-02T03:45:00Z", "105.5", "105.6"));
        assertEquals(0, engine.runIntraday(bars, config(), null,
            java.time.LocalTime.of(15, 15)).tradeCount());
    }

    private static ArrayList<MarketCandle> lateSession() {
        var bars = new ArrayList<MarketCandle>();
        Instant start = Instant.parse("2026-01-01T09:10:00Z");
        for (int i=0;i<6;i++) {
            bars.add(at(i+1,start.plusSeconds(i*300L).toString(),
                Integer.toString(100+i), Integer.toString(100+i)));
        }
        bars.add(at(7,"2026-01-01T09:40:00Z","105.5","105.6"));
        return bars;
    }

    private static MarketCandle at(int id,String instant,String open,String close) {
        Instant time=Instant.parse(instant);
        BigDecimal o=new BigDecimal(open), c=new BigDecimal(close);
        return new MarketCandle(id,101L,"NSE","TEST-EQ","test-token",
            UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),"FIVE_MINUTE",time,
            o,o.max(c).add(new BigDecimal("0.1")),o.min(c).subtract(new BigDecimal("0.1")),c,
            10000L+id*100L,"TEST_FIXTURE",time);
    }

    private static SmaBacktestEngine.Config config() {
        return new SmaBacktestEngine.Config(
            new BigDecimal("100000"), 3, 5, new BigDecimal("0.25"),
            new BigDecimal("0.0005"), new BigDecimal("0.001"),
            new BigDecimal("0.5"), new BigDecimal("2"));
    }

    private static List<MarketCandle> candles(int count) {
        List<MarketCandle> result = new ArrayList<>();
        Instant start = Instant.parse("2026-01-01T03:45:00Z");
        for (int i = 0; i < count; i++) {
            BigDecimal close = BigDecimal.valueOf(100 + (i * 0.8));
            BigDecimal open = close.subtract(new BigDecimal("0.20"));
            BigDecimal high = close.add(new BigDecimal("0.60"));
            BigDecimal low = close.subtract(new BigDecimal("0.60"));
            result.add(new MarketCandle(
                i + 1L, 101L, "NSE", "TEST-EQ", "test-token", UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
                "FIVE_MINUTE", start.plusSeconds(i * 300L), open, high, low, close,
                10_000L + i * 100L, "TEST_FIXTURE", start.plusSeconds(i * 300L)));
        }
        return List.copyOf(result);
    }
}