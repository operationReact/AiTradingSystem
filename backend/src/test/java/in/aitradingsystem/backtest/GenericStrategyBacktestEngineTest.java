package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.SwingDonchianBreakoutStrategy;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class GenericStrategyBacktestEngineTest {
    private static final Instant BASE = Instant.parse("2025-01-02T03:45:00Z");
    private final GenericStrategyBacktestEngine engine = new GenericStrategyBacktestEngine();
    private final GenericStrategyBacktestEngine.Config config =
            GenericStrategyBacktestEngine.Config.indiaReferenceDefaults(new BigDecimal("30000"), new BigDecimal("2"));

    /** Triggers once, on the bar whose close equals {@code marker}, with a fixed 95/110 bracket. */
    private static BacktestStrategy markerStrategy(BigDecimal marker) {
        return new BacktestStrategy() {
            @Override public String code() { return "STUB_V1"; }
            @Override public String version() { return "1"; }
            @Override public BacktestSignal evaluate(BacktestContext ctx) {
                MarketCandle last = ctx.candles().get(ctx.candles().size() - 1);
                if (last.close().compareTo(marker) == 0) {
                    BigDecimal stop = marker.multiply(new BigDecimal("0.95"));   // 95 when marker==100
                    BigDecimal target = marker.multiply(new BigDecimal("1.10")); // 110 when marker==100
                    return new BacktestSignal(true, last.close(), stop, target, last.candleTime(), List.of("stub"));
                }
                return BacktestSignal.none();
            }
        };
    }

    @Test
    void entersAfterSignalAndTakesProfitNetOfCosts() {
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),      // signal bar (close==100)
                candle(2, 101, 103, 100, 102, 1000),    // entry bar (open 101)
                candle(3, 109, 112, 108, 111, 1000));   // target 110 touched
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, config);

        assertEquals(1, result.tradeCount());
        BacktestTradeResult trade = result.trades().get(0);
        assertEquals("TAKE_PROFIT", trade.exitReason());
        assertEquals(BASE.plus(Duration.ofDays(2)), trade.entryAt()); // entered on bar index 2 (after the signal bar)
        assertTrue(trade.quantity() > 0);
        assertTrue(trade.grossPnl().signum() > 0);
        assertTrue(trade.netPnl().compareTo(trade.grossPnl()) < 0, "costs must reduce net below gross");
        assertTrue(trade.entryFee().signum() > 0 && trade.exitFee().signum() > 0);
    }

    @Test
    void evaluatesCompletedBarAsOfTheFollowingBarOpen() {
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),
                candle(2, 101, 103, 100, 102, 1000));
        List<Instant> cutoffs = new ArrayList<>();
        BacktestStrategy captureCutoff = new BacktestStrategy() {
            @Override public String code() { return "CUTOFF_TEST_V1"; }
            @Override public String version() { return "1"; }
            @Override public BacktestSignal evaluate(BacktestContext context) {
                cutoffs.add(context.cutoff());
                assertTrue(context.candles().getLast().candleTime().isBefore(context.cutoff()),
                        "the completed signal candle must precede the next-bar entry cutoff");
                return BacktestSignal.none();
            }
        };

        engine.run(captureCutoff, candles, config);

        assertEquals(candles.get(1).candleTime(), cutoffs.getFirst());
        assertEquals(candles.get(2).candleTime(), cutoffs.get(1));
    }

    @Test
    void stopIsAssumedFirstWhenBothStopAndTargetTouchInOneCandle() {
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),      // signal
                candle(2, 101, 103, 100, 102, 1000),    // entry
                candle(3, 101, 111, 94, 100, 1000));    // low<=95 and high>=110 -> stop first
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, config);
        assertEquals(1, result.tradeCount());
        assertEquals("STOP_LOSS", result.trades().get(0).exitReason());
        assertTrue(result.trades().get(0).netPnl().signum() < 0);
    }

    @Test
    void gapThroughStopAtOpenExitsAtOpen() {
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),      // signal
                candle(2, 101, 103, 100, 102, 1000),    // entry
                candle(3, 90, 92, 88, 89, 1000));       // gap down: open 90 <= stop 95
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, config);
        assertEquals("STOP_LOSS_GAP", result.trades().get(0).exitReason());
    }

    @Test
    void signalIsRecognisedOnlyAfterItsBarPreventingLookahead() {
        // Spike marker in the middle; a lookahead bug would enter before the spike bar.
        List<MarketCandle> candles = new ArrayList<>();
        for (int i = 0; i < 5; i++) candles.add(candle(i, 50, 51, 49, 50, 1000));
        candles.add(candle(5, 60, 61, 59, 999, 1000));        // marker bar (close==999)
        candles.add(candle(6, 999, 1200, 998, 1100, 1000));   // entry bar (next bar)
        candles.add(candle(7, 1100, 1300, 1090, 1250, 1000)); // target 110 already far below -> gap take profit
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("999")), candles, config);

        assertEquals(1, result.tradeCount());
        assertEquals(candles.get(6).candleTime(), result.trades().get(0).entryAt(), "entry must be the bar after the signal");
    }

    @Test
    void evaluationWindowExcludesWarmupSignals() {
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),      // signal in warmup
                candle(2, 101, 103, 100, 102, 1000),
                candle(3, 109, 112, 108, 111, 1000));
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, config,
                candles.get(3).candleTime());
        assertEquals(0, result.tradeCount(), "a signal before the evaluation window must not open a trade");
    }

    @Test
    void realSwingStrategyRunsThroughGenericEngineWithProvenance() {
        List<MarketCandle> candles = risingDaily(70);
        ScannerBacktestAdapter adapter = new ScannerBacktestAdapter(new SwingDonchianBreakoutStrategy());
        GenericBacktestRun run = engine.evaluate(adapter, candles, config, null, "dataset-test-v1",
                BASE, GenericBacktestRun.DataSource.FIXTURE);

        assertEquals(SwingDonchianBreakoutStrategy.NAME, run.strategyCode());
        assertEquals("1", run.strategyVersion());
        assertEquals(GenericBacktestRun.DataSource.FIXTURE, run.dataSource());
        assertEquals("dataset-test-v1", run.datasetVersion());
        assertTrue(run.result().candlesEvaluated() > 0);
        assertFalse(run.result().trades().stream().anyMatch(t ->
                t.stopLoss().compareTo(t.entryPrice()) >= 0 || t.targetPrice().compareTo(t.entryPrice()) <= 0),
                "every realised trade must have a valid long bracket");
    }

    @Test
    void entryBarFullSessionVolumeDoesNotApproveAFillWhenPriorLiquidityIsThin() {
        // Regression: the entry bar's own (full-session) volume used to approve a fill at its open.
        GenericStrategyBacktestEngine.Config liquid = new GenericStrategyBacktestEngine.Config(
                new BigDecimal("30000"), new BigDecimal("2"), new BigDecimal("0.0003"),
                new BigDecimal("0.0010"), new BigDecimal("0.0005"), 500L);
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 10),
                candle(1, 99, 101, 98, 100, 10),              // signal bar
                candle(2, 101, 103, 100, 102, 1_000_000),     // entry bar: huge session volume
                candle(3, 109, 112, 108, 111, 10));
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, liquid);
        assertEquals(0, result.tradeCount(), "prior 2-bar average volume 10 is below 500: no entry");
    }

    @Test
    void zeroEntryBarVolumeDoesNotBlockAnEntryWhenPriorLiquidityPasses() {
        GenericStrategyBacktestEngine.Config liquid = new GenericStrategyBacktestEngine.Config(
                new BigDecimal("30000"), new BigDecimal("2"), new BigDecimal("0.0003"),
                new BigDecimal("0.0010"), new BigDecimal("0.0005"), 500L);
        List<MarketCandle> candles = List.of(
                candle(0, 98, 99, 97, 98, 1000),
                candle(1, 99, 101, 98, 100, 1000),            // signal bar
                candle(2, 101, 103, 100, 102, 0),             // entry bar: volume unknown at open
                candle(3, 109, 112, 108, 111, 0));
        BacktestEngineResult result = engine.run(markerStrategy(new BigDecimal("100")), candles, liquid);
        assertEquals(1, result.tradeCount());
    }

    @Test
    void liquidityGateFailsClosedWithoutPriorBars() {
        List<MarketCandle> candles = List.of(candle(0, 98, 99, 97, 98, 1_000_000));
        assertFalse(GenericStrategyBacktestEngine.priorLiquidityOk(candles, 0, 1));
        assertTrue(GenericStrategyBacktestEngine.priorLiquidityOk(
                List.of(candle(0, 98, 99, 97, 98, 1000), candle(1, 98, 99, 97, 98, 0)), 1, 1000));
    }

    // ---- fixtures ----
    private static MarketCandle candle(int i, double open, double high, double low, double close, long volume) {
        Instant t = BASE.plus(Duration.ofDays(i));
        return new MarketCandle(i + 1, 1L, "NSE", "RELIANCE-EQ", "2885",
                java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), "ONE_DAY", t,
                bd(open), bd(high), bd(low), bd(close), volume, "TEST_FIXTURE", t);
    }

    private static List<MarketCandle> risingDaily(int n) {
        List<MarketCandle> bars = new ArrayList<>();
        double close = 100.0;
        for (int i = 0; i < n; i++) {
            double open = i == 0 ? close - 0.6 : bars.get(i - 1).close().doubleValue();
            bars.add(candle(i, open, close * 1.002, Math.min(open, close) * 0.998, close, 1000));
            close += 0.6;
        }
        return bars;
    }

    private static BigDecimal bd(double v) {
        return new BigDecimal(Double.toString(v));
    }
}
