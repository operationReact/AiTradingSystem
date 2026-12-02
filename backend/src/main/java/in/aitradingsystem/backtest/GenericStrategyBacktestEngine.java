package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Offline, deterministic, long-only backtest driven by any {@link BacktestStrategy} (and therefore
 * any scanner strategy via {@link ScannerBacktestAdapter}). Unlike {@link SmaBacktestEngine}, signal
 * logic and the stop/target bracket come from the strategy itself, so the eight daily swing
 * strategies can be evaluated with the same conservative trade mechanics.
 *
 * <p>Mechanics (documented and tested):
 * <ul>
 *   <li><b>No lookahead:</b> the strategy is evaluated on a point-in-time {@link BacktestContext}
 *       built from completed bars up to {@code i-1}; a signal there is entered at bar {@code i}'s
 *       open. Future candles are rejected by {@code BacktestContext}.</li>
 *   <li><b>Gaps:</b> if bar {@code i}'s open already sits at/beyond the stop or target, the position
 *       exits at the open (STOP_LOSS_GAP / TAKE_PROFIT_GAP).</li>
 *   <li><b>Stop and target in one candle:</b> the stop is assumed to fill first (conservative).</li>
 *   <li><b>Costs:</b> brokerage ({@code feeRate}) on both legs, an additional sell-side charge
 *       ({@code taxRate}, e.g. STT) on exit, and {@code slippageRate} worsening both fills.</li>
 *   <li><b>Liquidity (point-in-time):</b> the entry is approved only if the average volume of the up
 *       to {@link #LIQUIDITY_LOOKBACK} completed bars before the entry bar is at least
 *       {@code minLiquidityVolume}. The entry bar's own volume is never used: it is a full-session
 *       figure that is unknown at the open. No prior bars means no entry (fail closed).</li>
 * </ul>
 * This produces net-of-cost research metrics; it is never evidence of future profit.
 */
@Component
public final class GenericStrategyBacktestEngine {
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");
    private static final int MAX_QUANTITY = 1_000_000;

    public record Config(
            BigDecimal initialCapital,
            BigDecimal riskPerTradePercent,
            BigDecimal feeRate,
            BigDecimal taxRate,
            BigDecimal slippageRate,
            long minLiquidityVolume) {
        public Config {
            if (initialCapital == null || initialCapital.signum() <= 0) {
                throw new IllegalArgumentException("initialCapital must be positive");
            }
            if (riskPerTradePercent == null || riskPerTradePercent.signum() <= 0
                    || riskPerTradePercent.compareTo(new BigDecimal("10")) > 0) {
                throw new IllegalArgumentException("riskPerTradePercent must be in (0, 10]");
            }
            if (feeRate == null || feeRate.signum() < 0 || feeRate.compareTo(new BigDecimal("0.02")) > 0) {
                throw new IllegalArgumentException("feeRate must be in [0, 0.02]");
            }
            if (taxRate == null || taxRate.signum() < 0 || taxRate.compareTo(new BigDecimal("0.02")) > 0) {
                throw new IllegalArgumentException("taxRate must be in [0, 0.02]");
            }
            if (slippageRate == null || slippageRate.signum() < 0 || slippageRate.compareTo(new BigDecimal("0.05")) > 0) {
                throw new IllegalArgumentException("slippageRate must be in [0, 0.05]");
            }
            if (minLiquidityVolume < 0) throw new IllegalArgumentException("minLiquidityVolume must be >= 0");
        }

        /** India cash-equity reference defaults (configurable): 0.03% brokerage/leg, 0.1% sell STT+charges, 0.05% slippage. */
        public static Config indiaReferenceDefaults(BigDecimal initialCapital, BigDecimal riskPerTradePercent) {
            return new Config(initialCapital, riskPerTradePercent, new BigDecimal("0.0003"),
                    new BigDecimal("0.0010"), new BigDecimal("0.0005"), 0L);
        }
    }

    private record Position(int tradeNumber, Instant entryAt, BigDecimal entryPrice, int quantity,
                            BigDecimal stopLoss, BigDecimal targetPrice, BigDecimal entryFee) {}

    private record Exit(BigDecimal rawPrice, String reason) {}

    private record CloseResult(BigDecimal cashAfter, BacktestTradeResult trade) {}

    public BacktestEngineResult run(BacktestStrategy strategy, List<MarketCandle> candles, Config config) {
        return run(strategy, candles, config, null);
    }

    /**
     * Runs the backtest and wraps the result with full provenance (strategy version, dataset version,
     * symbol, as-of universe date, evaluation period, cost assumptions and an explicit fixture/real
     * data-source label). Prefer this over {@link #run} so no result is reported without its context.
     */
    public GenericBacktestRun evaluate(BacktestStrategy strategy, List<MarketCandle> candles, Config config,
            Instant evaluationStartInclusive, String datasetVersion, Instant universeAsOf,
            GenericBacktestRun.DataSource dataSource) {
        BacktestEngineResult result = run(strategy, candles, config, evaluationStartInclusive);
        MarketCandle first = candles.get(0);
        Instant evalStart = evaluationStartInclusive != null ? evaluationStartInclusive : first.candleTime();
        Instant evalEnd = candles.get(candles.size() - 1).candleTime();
        return new GenericBacktestRun(strategy.code(), strategy.version(), datasetVersion,
                first.tradingSymbol(), first.exchange(), first.interval(), universeAsOf, evalStart, evalEnd,
                dataSource, config, result);
    }

    public BacktestEngineResult run(BacktestStrategy strategy, List<MarketCandle> candles, Config config,
            Instant evaluationStartInclusive) {
        if (strategy == null || candles == null || config == null) {
            throw new IllegalArgumentException("strategy, candles and config are required");
        }
        if (candles.size() < 2) throw new IllegalArgumentException("at least two candles are required");
        validateChronology(candles);

        int evaluatedCandles = evaluationStartInclusive == null ? candles.size()
                : (int) candles.stream().filter(c -> !c.candleTime().isBefore(evaluationStartInclusive)).count();

        BigDecimal cash = money(config.initialCapital());
        BigDecimal grossPnl = ZERO_MONEY;
        BigDecimal totalFees = ZERO_MONEY;
        BigDecimal totalWins = ZERO_MONEY;
        BigDecimal totalLosses = ZERO_MONEY;
        BigDecimal peakEquity = cash;
        BigDecimal maxDrawdown = ZERO_MONEY;
        List<BacktestTradeResult> trades = new ArrayList<>();
        Position position = null;

        for (int i = 1; i < candles.size(); i++) {
            MarketCandle candle = candles.get(i);
            boolean exitedThisCandle = false;

            if (position != null) {
                Exit exit = exitForExistingPosition(position, candle);
                if (exit != null) {
                    CloseResult closed = close(position, candle.candleTime(), exit.rawPrice(), exit.reason(), cash, config);
                    cash = closed.cashAfter();
                    trades.add(closed.trade());
                    grossPnl = grossPnl.add(closed.trade().grossPnl());
                    totalFees = totalFees.add(closed.trade().exitFee());
                    if (closed.trade().netPnl().signum() > 0) totalWins = totalWins.add(closed.trade().netPnl());
                    else if (closed.trade().netPnl().signum() < 0) totalLosses = totalLosses.add(closed.trade().netPnl().abs());
                    position = null;
                    exitedThisCandle = true;
                }
            }

            boolean inWindow = evaluationStartInclusive == null || !candle.candleTime().isBefore(evaluationStartInclusive);
            if (position == null && !exitedThisCandle && inWindow) {
                // Evaluate the prior completed bar as of the next bar's open. Using the prior
                // candle's timestamp as the cutoff is unsafe for date-labelled daily candles,
                // whose timestamp may be midnight even though their close is only known later.
                BacktestSignal signal = evaluateAt(strategy, candles, i - 1, candle.candleTime(), cash);
                if (signal != null && signal.triggered()) {
                    position = openAtNextBar(signal, candles, i, trades.size() + 1, cash, config);
                    if (position != null) {
                        BigDecimal entryCost = position.entryPrice().multiply(BigDecimal.valueOf(position.quantity()));
                        cash = money(cash.subtract(entryCost).subtract(position.entryFee()));
                        totalFees = totalFees.add(position.entryFee());
                        Exit sameBar = exitAfterEntry(position, candle);
                        if (sameBar != null) {
                            CloseResult closed = close(position, candle.candleTime(), sameBar.rawPrice(), sameBar.reason(), cash, config);
                            cash = closed.cashAfter();
                            trades.add(closed.trade());
                            grossPnl = grossPnl.add(closed.trade().grossPnl());
                            totalFees = totalFees.add(closed.trade().exitFee());
                            if (closed.trade().netPnl().signum() > 0) totalWins = totalWins.add(closed.trade().netPnl());
                            else if (closed.trade().netPnl().signum() < 0) totalLosses = totalLosses.add(closed.trade().netPnl().abs());
                            position = null;
                        }
                    }
                }
            }

            BigDecimal equity = position == null ? cash
                    : cash.add(candle.close().multiply(BigDecimal.valueOf(position.quantity())));
            if (equity.compareTo(peakEquity) > 0) peakEquity = equity;
            BigDecimal drawdown = peakEquity.signum() == 0 ? ZERO_MONEY
                    : peakEquity.subtract(equity).max(BigDecimal.ZERO).multiply(HUNDRED).divide(peakEquity, 6, RoundingMode.HALF_UP);
            if (drawdown.compareTo(maxDrawdown) > 0) maxDrawdown = drawdown;
        }

        if (position != null) {
            MarketCandle last = candles.getLast();
            CloseResult closed = close(position, last.candleTime(), last.close(), "END_OF_PERIOD", cash, config);
            cash = closed.cashAfter();
            trades.add(closed.trade());
            grossPnl = grossPnl.add(closed.trade().grossPnl());
            totalFees = totalFees.add(closed.trade().exitFee());
            if (closed.trade().netPnl().signum() > 0) totalWins = totalWins.add(closed.trade().netPnl());
            else if (closed.trade().netPnl().signum() < 0) totalLosses = totalLosses.add(closed.trade().netPnl().abs());
        }

        int tradeCount = trades.size();
        int wins = (int) trades.stream().filter(t -> t.netPnl().signum() > 0).count();
        int losses = (int) trades.stream().filter(t -> t.netPnl().signum() < 0).count();
        BigDecimal winRate = tradeCount == 0 ? ZERO_MONEY
                : BigDecimal.valueOf(wins).multiply(HUNDRED).divide(BigDecimal.valueOf(tradeCount), 4, RoundingMode.HALF_UP);
        BigDecimal netPnl = money(cash.subtract(config.initialCapital()));
        BigDecimal totalReturn = config.initialCapital().signum() == 0 ? ZERO_MONEY
                : netPnl.multiply(HUNDRED).divide(config.initialCapital(), 4, RoundingMode.HALF_UP);
        BigDecimal profitFactor = totalLosses.signum() == 0 ? null : totalWins.divide(totalLosses, 4, RoundingMode.HALF_UP);

        return new BacktestEngineResult(evaluatedCandles, tradeCount, wins, losses, money(winRate), money(grossPnl),
                money(totalFees), netPnl, money(cash), totalReturn, money(maxDrawdown), profitFactor, List.copyOf(trades));
    }

    /** Evaluates the strategy on completed bars [0, signalIndex] with a point-in-time cutoff. */
    private BacktestSignal evaluateAt(BacktestStrategy strategy, List<MarketCandle> candles, int signalIndex,
            Instant asOf, BigDecimal cash) {
        List<MarketCandle> view = new ArrayList<>(candles.subList(0, signalIndex + 1));
        MarketCandle signalCandle = candles.get(signalIndex);
        BacktestContext context = new BacktestContext(
                signalCandle.instrumentId(), signalCandle.tradingSymbol(), signalCandle.exchange(),
                signalCandle.interval(), asOf, view, null,
                new BacktestAccountState(money(cash), money(cash), BigDecimal.ZERO));
        return strategy.evaluate(context);
    }

    static final int LIQUIDITY_LOOKBACK = 20;

    /** True when the mean volume of up to {@link #LIQUIDITY_LOOKBACK} bars strictly before entryIndex passes. */
    static boolean priorLiquidityOk(List<MarketCandle> candles, int entryIndex, long minAverageVolume) {
        int from = Math.max(0, entryIndex - LIQUIDITY_LOOKBACK);
        int priorBars = entryIndex - from;
        if (priorBars <= 0) return false;
        long total = 0L;
        for (int k = from; k < entryIndex; k++) total += candles.get(k).volume();
        return total >= minAverageVolume * priorBars;
    }

    private Position openAtNextBar(BacktestSignal signal, List<MarketCandle> candles, int entryIndex,
            int tradeNumber, BigDecimal cash, Config config) {
        MarketCandle entryCandle = candles.get(entryIndex);
        if (config.minLiquidityVolume() > 0 && !priorLiquidityOk(candles, entryIndex, config.minLiquidityVolume())) {
            return null;
        }
        BigDecimal entryPrice = price(entryCandle.open().multiply(BigDecimal.ONE.add(config.slippageRate())));
        BigDecimal stop = signal.stopPrice();
        BigDecimal target = signal.targetPrice();
        // A valid long bracket must straddle the realized entry; a gap through either side skips the trade.
        if (stop.signum() <= 0 || stop.compareTo(entryPrice) >= 0 || target.compareTo(entryPrice) <= 0) return null;

        BigDecimal riskPerShare = entryPrice.subtract(stop);
        BigDecimal riskBudget = cash.multiply(config.riskPerTradePercent()).divide(HUNDRED, 8, RoundingMode.HALF_UP);
        int byRisk = riskBudget.divide(riskPerShare, 0, RoundingMode.DOWN).min(BigDecimal.valueOf(MAX_QUANTITY)).intValue();
        BigDecimal costPerShare = entryPrice.multiply(BigDecimal.ONE.add(config.feeRate()));
        int byCash = cash.divide(costPerShare, 0, RoundingMode.DOWN).min(BigDecimal.valueOf(MAX_QUANTITY)).intValue();
        int quantity = Math.min(byRisk, byCash);
        if (quantity < 1) return null;

        BigDecimal entryFee = money(entryPrice.multiply(BigDecimal.valueOf(quantity)).multiply(config.feeRate()));
        return new Position(tradeNumber, entryCandle.candleTime(), entryPrice, quantity, stop, target, entryFee);
    }

    private Exit exitForExistingPosition(Position position, MarketCandle candle) {
        if (candle.open().compareTo(position.stopLoss()) <= 0) return new Exit(candle.open(), "STOP_LOSS_GAP");
        if (candle.open().compareTo(position.targetPrice()) >= 0) return new Exit(candle.open(), "TAKE_PROFIT_GAP");
        return exitAfterEntry(position, candle);
    }

    private Exit exitAfterEntry(Position position, MarketCandle candle) {
        boolean stopTouched = candle.low().compareTo(position.stopLoss()) <= 0;
        boolean targetTouched = candle.high().compareTo(position.targetPrice()) >= 0;
        if (stopTouched) return new Exit(position.stopLoss(), "STOP_LOSS"); // conservative: stop first on both-touched
        if (targetTouched) return new Exit(position.targetPrice(), "TAKE_PROFIT");
        return null;
    }

    private CloseResult close(Position position, Instant exitAt, BigDecimal rawExitPrice, String reason,
            BigDecimal cashBeforeExit, Config config) {
        BigDecimal exitPrice = price(rawExitPrice.multiply(BigDecimal.ONE.subtract(config.slippageRate())));
        BigDecimal quantity = BigDecimal.valueOf(position.quantity());
        BigDecimal exitFee = money(exitPrice.multiply(quantity).multiply(config.feeRate().add(config.taxRate())));
        BigDecimal gross = money(exitPrice.subtract(position.entryPrice()).multiply(quantity));
        BigDecimal net = money(gross.subtract(position.entryFee()).subtract(exitFee));
        BigDecimal cashAfter = money(cashBeforeExit.add(exitPrice.multiply(quantity)).subtract(exitFee));
        BacktestTradeResult trade = new BacktestTradeResult(position.tradeNumber(), position.entryAt(), exitAt,
                position.entryPrice(), exitPrice, position.quantity(), position.stopLoss(), position.targetPrice(),
                gross, position.entryFee(), exitFee, net, reason);
        return new CloseResult(cashAfter, trade);
    }

    private static void validateChronology(List<MarketCandle> candles) {
        Instant previous = null;
        for (MarketCandle candle : candles) {
            if (candle == null || candle.candleTime() == null || candle.open() == null || candle.high() == null
                    || candle.low() == null || candle.close() == null) {
                throw new IllegalArgumentException("Candle history contains incomplete rows");
            }
            if (previous != null && !candle.candleTime().isAfter(previous)) {
                throw new IllegalArgumentException("Candle history must be strictly chronological");
            }
            previous = candle.candleTime();
        }
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal price(BigDecimal value) {
        return value.setScale(6, RoundingMode.HALF_UP);
    }
}
