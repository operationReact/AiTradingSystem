package in.aitradingsystem.backtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.StrategyRegistry;
import in.aitradingsystem.scanner.VolumeBreakoutStrategy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StrategyBacktestEngineTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime SQUARE_OFF = LocalTime.of(15, 15);

    private static Instant at(int day, int hour, int minute) {
        return ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, IST).toInstant();
    }

    private static MarketCandle bar(Instant time, String open, String high, String low, String close, long volume) {
        return new MarketCandle(0L, 1L, "NSE", "TEST", "1", UUID.nameUUIDFromBytes("cat".getBytes()),
                "FIVE_MINUTE", time, new BigDecimal(open), new BigDecimal(high), new BigDecimal(low),
                new BigDecimal(close), volume, "TEST_FIXTURE", time);
    }

    private static StrategyBacktestEngine.ExecutionConfig config(String slippage, String fee) {
        return new StrategyBacktestEngine.ExecutionConfig("TEST", 1L, "NSE", "TEST", "FIVE_MINUTE",
                new BigDecimal("100000"), new BigDecimal("1"), new BigDecimal(fee),
                new BigDecimal(slippage), SQUARE_OFF);
    }

    /** Triggers on exactly the signal candle at {@code triggerHistorySize}, with fixed stop and target. */
    private static class ScriptedStrategy implements BacktestStrategy {
        private final int triggerHistorySize;
        private final String stop;
        private final String target;
        final List<Instant> lastSeenCandleTimes = new ArrayList<>();
        final List<Integer> historySizes = new ArrayList<>();

        ScriptedStrategy(int triggerHistorySize, String stop, String target) {
            this.triggerHistorySize = triggerHistorySize;
            this.stop = stop;
            this.target = target;
        }

        @Override public String code() { return "SCRIPTED"; }
        @Override public String version() { return "test"; }

        @Override
        public BacktestSignal evaluate(BacktestContext context) {
            historySizes.add(context.candles().size());
            lastSeenCandleTimes.add(context.candles().getLast().candleTime());
            if (context.candles().size() != triggerHistorySize) return BacktestSignal.none();
            return new BacktestSignal(true, new BigDecimal("100"), new BigDecimal(stop), new BigDecimal(target),
                    context.cutoff(), List.of("SCRIPTED"));
        }
    }

    @Test
    void strategyNeverObservesCandlesAfterItsSignalCandle() {
        List<MarketCandle> candles = new ArrayList<>();
        for (int m = 0; m < 12; m++) {
            candles.add(bar(at(2, 9, 15).plusSeconds(300L * m), "100", "101", "99", "100", 100));
        }
        var strategy = new ScriptedStrategy(-1, "95", "110");

        new StrategyBacktestEngine().run(candles, strategy, 3, config("0", "0"), null);

        assertThat(strategy.historySizes).isNotEmpty();
        for (int k = 0; k < strategy.historySizes.size(); k++) {
            int size = strategy.historySizes.get(k);
            // Evaluation at execution index i sees exactly candles [0..i-1].
            assertThat(strategy.lastSeenCandleTimes.get(k)).isEqualTo(candles.get(size - 1).candleTime());
            assertThat(size).isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void entersAtNextOpenAndExitsAtStopWhenStopIsTouched() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 9, 15), "100", "101", "99", "100", 100),
            bar(at(2, 9, 20), "100", "101", "99", "100", 100),
            bar(at(2, 9, 25), "100", "101", "99", "100", 100),   // signal candle (index 2)
            bar(at(2, 9, 30), "100", "105", "99", "104", 100),   // entry at this open
            bar(at(2, 9, 35), "104", "105", "99", "104", 100),
            bar(at(2, 9, 40), "100", "100", "94", "95", 100));   // touches stop 95

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0", "0"), null);

        assertThat(result.tradeCount()).isEqualTo(1);
        BacktestTradeResult trade = result.trades().getFirst();
        assertThat(trade.entryAt()).isEqualTo(at(2, 9, 30));
        assertThat(trade.entryPrice()).isEqualByComparingTo("100.000000");
        assertThat(trade.exitReason()).isEqualTo("STOP_LOSS");
        assertThat(trade.exitPrice()).isEqualByComparingTo("95");
        // risk budget 1% of 100000 = 1000; risk per share 5 => 200 shares.
        assertThat(trade.quantity()).isEqualTo(200);
        assertThat(trade.netPnl()).isEqualByComparingTo("-1000.00");
        assertThat(result.finalEquity()).isEqualByComparingTo("99000.00");
    }

    @Test
    void stopWinsWhenOneBarTouchesBothStopAndTarget() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 9, 15), "100", "101", "99", "100", 100),
            bar(at(2, 9, 20), "100", "101", "99", "100", 100),
            bar(at(2, 9, 25), "100", "101", "99", "100", 100),
            bar(at(2, 9, 30), "100", "111", "94", "100", 100),  // both stop (95) and target (110) touched
            bar(at(2, 9, 35), "100", "100", "100", "100", 100));

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0", "0"), null);

        assertThat(result.trades().getFirst().exitReason()).isEqualTo("STOP_LOSS");
        assertThat(result.trades().getFirst().exitPrice()).isEqualByComparingTo("95");
    }

    @Test
    void feesAndSlippageReconcileExactlyToGrossMinusCosts() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 9, 15), "100", "101", "99", "100", 100),
            bar(at(2, 9, 20), "100", "101", "99", "100", 100),
            bar(at(2, 9, 25), "100", "101", "99", "100", 100),
            bar(at(2, 9, 30), "100", "101", "99", "100", 100),
            bar(at(2, 9, 35), "100", "111", "99", "110", 100));  // target 110 reached

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0.001", "0.0005"), null);

        BacktestTradeResult trade = result.trades().getFirst();
        assertThat(trade.exitReason()).isEqualTo("TAKE_PROFIT");
        // Adverse slippage on both sides.
        assertThat(trade.entryPrice()).isEqualByComparingTo("100.100000");
        assertThat(trade.exitPrice()).isEqualByComparingTo("109.890000");
        // Net P&L is gross less the entry and exit fees exactly.
        assertThat(trade.netPnl()).isEqualByComparingTo(trade.grossPnl().subtract(trade.entryFee()).subtract(trade.exitFee()));
        assertThat(result.totalFees()).isEqualByComparingTo(trade.entryFee().add(trade.exitFee()));
        assertThat(result.netPnl()).isEqualByComparingTo(trade.netPnl());
        assertThat(result.totalFees().signum()).isPositive();
    }

    @Test
    void openPositionIsAutomaticallySquaredOffBeforeTheClose() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 15, 0), "100", "101", "99", "100", 100),
            bar(at(2, 15, 5), "100", "101", "99", "100", 100),
            bar(at(2, 15, 10), "100", "101", "99", "100", 100),   // signal
            bar(at(2, 15, 11), "100", "101", "99", "100", 100),   // entry (before square-off)
            bar(at(2, 15, 15), "102", "103", "101", "102", 100)); // square-off at this open

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0", "0"), null);

        assertThat(result.tradeCount()).isEqualTo(1);
        BacktestTradeResult trade = result.trades().getFirst();
        assertThat(trade.exitReason()).isEqualTo("AUTO_SQUARE_OFF");
        assertThat(trade.exitAt()).isEqualTo(at(2, 15, 15));
        assertThat(trade.exitPrice()).isEqualByComparingTo("102");
    }

    @Test
    void noEntryIsOpenedAtOrAfterSquareOff() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 15, 0), "100", "101", "99", "100", 100),
            bar(at(2, 15, 5), "100", "101", "99", "100", 100),
            bar(at(2, 15, 10), "100", "101", "99", "100", 100),   // signal at 15:10
            bar(at(2, 15, 15), "100", "101", "99", "100", 100));  // entry would be at 15:15: blocked

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0", "0"), null);

        assertThat(result.tradeCount()).isZero();
    }

    @Test
    void positionNeverCarriesAcrossASessionBoundary() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 15, 0), "100", "101", "99", "100", 100),
            bar(at(2, 15, 5), "100", "101", "99", "100", 100),
            bar(at(2, 15, 10), "100", "101", "99", "100", 100),   // last signal of day 2
            bar(at(3, 9, 15), "100", "101", "99", "100", 100),    // next session: no execution
            bar(at(3, 9, 20), "100", "111", "99", "110", 100));

        var result = new StrategyBacktestEngine().run(candles, new ScriptedStrategy(3, "95", "110"), 3,
            config("0", "0"), null);

        assertThat(result.tradeCount()).isZero();
    }

    @Test
    void missingSameSessionExitRejectsReplayInsteadOfUsingNextDayOpen() {
        List<MarketCandle> candles = List.of(
            bar(at(2, 14, 50), "100", "101", "99", "100", 100),
            bar(at(2, 14, 55), "100", "101", "99", "100", 100),
            bar(at(2, 15, 0), "100", "101", "99", "100", 100),
            bar(at(2, 15, 5), "100", "101", "99", "100", 100),
            bar(at(2, 15, 10), "101", "102", "99", "101", 100),
            bar(at(3, 9, 15), "120", "121", "119", "120", 100));

        assertThatThrownBy(() -> new StrategyBacktestEngine().run(candles,
            new ScriptedStrategy(3, "95", "110"), 3, config("0", "0"), null))
            .isInstanceOfSatisfying(BacktestException.class,
                ex -> assertThat(ex.code()).isEqualTo("SESSION_EXIT_DATA_MISSING"));
    }

    @Test
    void entriesAreRestrictedToTheEvaluationWindowWhileWarmUpUsesEarlierCandles() {
        List<MarketCandle> candles = new ArrayList<>();
        for (int m = 0; m < 12; m++) {
            candles.add(bar(at(2, 9, 15).plusSeconds(300L * m), "100", "100", "100", "100", 100));
        }
        // Every candle from index 3 onward is a valid signal; entries must begin at the window start.
        var strategy = new ScriptedStrategy(-1, "95", "110") {
            @Override public BacktestSignal evaluate(BacktestContext context) {
                return new BacktestSignal(true, new BigDecimal("100"), new BigDecimal("95"),
                    new BigDecimal("110"), context.cutoff(), List.of("ALWAYS"));
            }
        };
        Instant windowStart = candles.get(6).candleTime();

        var result = new StrategyBacktestEngine().run(candles, strategy, 3, config("0", "0"), windowStart);

        assertThat(result.tradeCount()).isPositive();
        assertThat(result.trades()).allSatisfy(t -> assertThat(t.entryAt()).isAfterOrEqualTo(windowStart));
    }

    @Test
    void realVolumeBreakoutScannerRunsThroughTheAdapterWithoutDuplicatedLogic() {
        var catalog = new ScannerBacktestCatalog(new StrategyRegistry(List.of(new VolumeBreakoutStrategy())));
        Optional<ScannerBacktestCatalog.Selection> selection = catalog.require("VOLUME_BREAKOUT_V1");
        assertThat(selection).isPresent();
        assertThat(selection.get().minimumCandles()).isEqualTo(21);
        assertThat(catalog.require("NOT_A_STRATEGY")).isEmpty();

        List<MarketCandle> candles = new ArrayList<>();
        for (int m = 0; m < 21; m++) {
            candles.add(bar(at(2, 9, 15).plusSeconds(300L * m), "100", "101", "99", "100", 100));
        }
        candles.add(bar(at(2, 9, 15).plusSeconds(300L * 21), "100", "104", "99.5", "103", 300)); // breakout
        candles.add(bar(at(2, 9, 15).plusSeconds(300L * 22), "103.5", "106", "103", "105", 100)); // entry open
        candles.add(bar(at(2, 9, 15).plusSeconds(300L * 23), "105", "111", "104", "110.5", 100)); // target

        var result = new StrategyBacktestEngine().run(candles, selection.get().strategy(),
            selection.get().minimumCandles(), config("0", "0"), null);

        assertThat(result.tradeCount()).isEqualTo(1);
        BacktestTradeResult trade = result.trades().getFirst();
        assertThat(trade.exitReason()).isEqualTo("TAKE_PROFIT");
        assertThat(trade.stopLoss()).isEqualByComparingTo("99.50");
        assertThat(trade.targetPrice()).isEqualByComparingTo("110.00");
    }

    @Test
    void rejectsInvalidExecutionAssumptions() {
        assertThatThrownBy(() -> config("0.06", "0"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("slippageRate");
        assertThatThrownBy(() -> config("0", "0.02"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("feeRate");
    }
}
