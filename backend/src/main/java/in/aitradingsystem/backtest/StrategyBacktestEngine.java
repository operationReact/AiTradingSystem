package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Deterministic, long-only intraday backtest for any {@link BacktestStrategy}, including
 * scanner strategies wrapped by {@link ScannerBacktestAdapter}.
 *
 * <p>Execution model (identical to {@link SmaBacktestEngine} where they overlap):
 * a signal is computed from completed candles only (point-in-time view, cutoff = signal candle
 * time); the trade is filled at the next observed candle's open with adverse slippage; fees apply
 * on both sides; when one bar touches both stop and target, the stop is assumed first.
 *
 * <p>Intraday-specific rules: a position never carries across an IST session boundary, new entries
 * are blocked at or after the square-off time, and any open position is flattened at the square-off
 * time. Missing candles are never synthesized; a signal whose execution candle is not in the same
 * session is skipped. If a position is still open when the next session begins,
 * the required prior-session exit observation is missing and the replay fails closed.
 *
 * <p>The engine performs no broker call, reads no live price and writes nothing. It reuses
 * strategy logic from the scanner classes and does not duplicate it.
 */
@Component
public final class StrategyBacktestEngine {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");
    private static final int MAX_QUANTITY = 10_000;

    public record ExecutionConfig(
            String instrumentLabel,
            long instrumentId,
            String exchange,
            String tradingSymbol,
            String interval,
            BigDecimal initialCapital,
            BigDecimal riskPerTradePercent,
            BigDecimal feeRate,
            BigDecimal slippageRate,
            LocalTime squareOffTime) {

        public ExecutionConfig {
            if (instrumentId < 1) throw new IllegalArgumentException("instrumentId must be positive");
            if (exchange == null || exchange.isBlank()) throw new IllegalArgumentException("exchange is required");
            if (tradingSymbol == null || tradingSymbol.isBlank()) throw new IllegalArgumentException("tradingSymbol is required");
            if (interval == null || interval.isBlank()) throw new IllegalArgumentException("interval is required");
            if (initialCapital == null || initialCapital.signum() <= 0) {
                throw new IllegalArgumentException("initialCapital must be positive");
            }
            if (riskPerTradePercent == null || riskPerTradePercent.signum() <= 0
                    || riskPerTradePercent.compareTo(new BigDecimal("5")) > 0) {
                throw new IllegalArgumentException("riskPerTradePercent must be greater than 0 and at most 5");
            }
            if (feeRate == null || feeRate.signum() < 0 || feeRate.compareTo(new BigDecimal("0.01")) > 0) {
                throw new IllegalArgumentException("feeRate must be between 0 and 0.01");
            }
            if (slippageRate == null || slippageRate.signum() < 0
                    || slippageRate.compareTo(new BigDecimal("0.05")) > 0) {
                throw new IllegalArgumentException("slippageRate must be between 0 and 0.05");
            }
            if (squareOffTime == null) throw new IllegalArgumentException("squareOffTime is required");
        }
    }

    private record Position(
            int tradeNumber,
            Instant entryAt,
            LocalDate entrySession,
            BigDecimal entryPrice,
            int quantity,
            BigDecimal stopLoss,
            BigDecimal targetPrice,
            BigDecimal entryFee) {}

    private record Exit(BigDecimal rawPrice, String reason) {}

    /**
     * Runs {@code strategy} over chronological candles.
     *
     * @param minimumCandles the strategy's warm-up requirement; history passed to it is always at least this long
     * @param evaluationStartInclusive when non-null, new entries are restricted to candles at or after this
     *                                 instant while earlier candles serve only as warm-up history
     */
    public BacktestEngineResult run(List<MarketCandle> candles, BacktestStrategy strategy, int minimumCandles,
                                    ExecutionConfig config, Instant evaluationStartInclusive) {
        if (strategy == null) throw new IllegalArgumentException("strategy is required");
        if (config == null) throw new IllegalArgumentException("config is required");
        if (minimumCandles < 1) throw new IllegalArgumentException("minimumCandles must be positive");
        BacktestDataGuard.validateChronology(candles);
        if (candles.size() < minimumCandles + 1) {
            throw new IllegalArgumentException("Insufficient candles: at least minimumCandles + 1 are required");
        }

        int evaluatedCandles = 0;
        BigDecimal cash = config.initialCapital().setScale(2, RoundingMode.HALF_UP);
        BigDecimal grossPnl = ZERO_MONEY;
        BigDecimal totalFees = ZERO_MONEY;
        BigDecimal totalWins = ZERO_MONEY;
        BigDecimal totalLosses = ZERO_MONEY;
        BigDecimal peakEquity = cash;
        BigDecimal maxDrawdown = ZERO_MONEY;
        List<BacktestTradeResult> trades = new ArrayList<>();
        Position position = null;

        for (int i = minimumCandles; i < candles.size(); i++) {
            MarketCandle candle = candles.get(i);
            boolean inWindow = evaluationStartInclusive == null
                    || !candle.candleTime().isBefore(evaluationStartInclusive);
            if (inWindow) evaluatedCandles++;
            boolean closedThisCandle = false;

            if (position != null) {
                Exit exit = exitForPosition(position, candle, config.squareOffTime());
                if (exit != null) {
                    cash = settle(position, candle.candleTime(), exit, cash, config, trades);
                    position = null;
                    closedThisCandle = true;
                }
            }

            if (position == null && !closedThisCandle && inWindow) {
                MarketCandle signalCandle = candles.get(i - 1);
                boolean sameSession = session(signalCandle.candleTime()).equals(session(candle.candleTime()));
                boolean beforeSquareOff = localTime(candle.candleTime()).isBefore(config.squareOffTime());
                if (sameSession && beforeSquareOff) {
                    BacktestSignal signal = strategy.evaluate(new BacktestContext(
                            config.instrumentId(), config.tradingSymbol(), config.exchange(), config.interval(),
                            signalCandle.candleTime(), candles.subList(0, i), null,
                            new BacktestAccountState(cash, cash, BigDecimal.ZERO)));
                    if (signal.triggered()) {
                        position = openAtNextOpen(signal, candle, trades.size() + 1, cash, config);
                        if (position != null) {
                            BigDecimal entryCost = position.entryPrice()
                                    .multiply(BigDecimal.valueOf(position.quantity()));
                            cash = cash.subtract(entryCost).subtract(position.entryFee()).setScale(2, RoundingMode.HALF_UP);

                            // The entry bar may also touch stop or target; stop wins if both do.
                            Exit sameBar = exitAfterEntry(position, candle);
                            if (sameBar != null) {
                                cash = settle(position, candle.candleTime(), sameBar, cash, config, trades);
                                position = null;
                            }
                        }
                    }
                }
            }

            BigDecimal equity = position == null ? cash
                    : cash.add(candle.close().multiply(BigDecimal.valueOf(position.quantity())));
            if (equity.compareTo(peakEquity) > 0) peakEquity = equity;
            BigDecimal drawdown = peakEquity.signum() == 0 ? ZERO_MONEY
                    : peakEquity.subtract(equity).multiply(HUNDRED).divide(peakEquity, 6, RoundingMode.HALF_UP);
            if (drawdown.compareTo(maxDrawdown) > 0) maxDrawdown = drawdown;
        }

        if (position != null) {
            MarketCandle last = candles.getLast();
            cash = settle(position, last.candleTime(), new Exit(last.close(), "END_OF_PERIOD"), cash, config, trades);
        }

        // All trade-level totals derive from the recorded trades, so each fee is counted exactly once.
        for (BacktestTradeResult trade : trades) {
            grossPnl = grossPnl.add(trade.grossPnl());
            totalFees = totalFees.add(trade.entryFee()).add(trade.exitFee());
            if (trade.netPnl().signum() > 0) totalWins = totalWins.add(trade.netPnl());
            else if (trade.netPnl().signum() < 0) totalLosses = totalLosses.add(trade.netPnl().abs());
        }

        int tradeCount = trades.size();
        int wins = (int) trades.stream().filter(t -> t.netPnl().signum() > 0).count();
        int losses = (int) trades.stream().filter(t -> t.netPnl().signum() < 0).count();
        BigDecimal winRate = tradeCount == 0 ? ZERO_MONEY
                : BigDecimal.valueOf(wins).multiply(HUNDRED)
                    .divide(BigDecimal.valueOf(tradeCount), 4, RoundingMode.HALF_UP);
        BigDecimal netPnl = cash.subtract(config.initialCapital()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalReturn = netPnl.multiply(HUNDRED)
                .divide(config.initialCapital(), 4, RoundingMode.HALF_UP);
        BigDecimal profitFactor = totalLosses.signum() == 0 ? null
                : totalWins.divide(totalLosses, 4, RoundingMode.HALF_UP);

        return new BacktestEngineResult(evaluatedCandles, tradeCount, wins, losses,
                winRate.setScale(2, RoundingMode.HALF_UP), grossPnl.setScale(2, RoundingMode.HALF_UP),
                totalFees.setScale(2, RoundingMode.HALF_UP), netPnl, cash, totalReturn,
                maxDrawdown.setScale(2, RoundingMode.HALF_UP), profitFactor, List.copyOf(trades));
    }

    private Position openAtNextOpen(BacktestSignal signal, MarketCandle entry, int tradeNumber,
                                    BigDecimal cash, ExecutionConfig config) {
        BigDecimal entryPrice = entry.open().multiply(BigDecimal.ONE.add(config.slippageRate()))
                .setScale(6, RoundingMode.HALF_UP);
        BigDecimal stop = signal.stopPrice().setScale(6, RoundingMode.HALF_UP);
        BigDecimal target = signal.targetPrice().setScale(6, RoundingMode.HALF_UP);
        if (stop.signum() <= 0 || stop.compareTo(entryPrice) >= 0 || target.compareTo(entryPrice) <= 0) {
            return null;
        }
        BigDecimal riskPerShare = entryPrice.subtract(stop);
        BigDecimal riskBudget = cash.multiply(config.riskPerTradePercent())
                .divide(HUNDRED, 8, RoundingMode.HALF_UP);
        int byRisk = riskBudget.divide(riskPerShare, 0, RoundingMode.DOWN)
                .min(BigDecimal.valueOf(MAX_QUANTITY)).intValue();
        BigDecimal costPerShare = entryPrice.multiply(BigDecimal.ONE.add(config.feeRate()));
        int byCash = cash.divide(costPerShare, 0, RoundingMode.DOWN)
                .min(BigDecimal.valueOf(MAX_QUANTITY)).intValue();
        int quantity = Math.min(byRisk, byCash);
        if (quantity < 1) return null;
        BigDecimal entryFee = entryPrice.multiply(BigDecimal.valueOf(quantity)).multiply(config.feeRate())
                .setScale(2, RoundingMode.HALF_UP);
        return new Position(tradeNumber, entry.candleTime(), session(entry.candleTime()), entryPrice,
                quantity, stop, target, entryFee);
    }

    private Exit exitForPosition(Position position, MarketCandle candle, LocalTime squareOff) {
        if (!session(candle.candleTime()).equals(position.entrySession())) {
            throw new BacktestException("SESSION_EXIT_DATA_MISSING",
                "No observed same-session exit for an open intraday position on " + position.entrySession()
                    + "; next-session opening prices cannot be substituted");
        }
        if (!localTime(candle.candleTime()).isBefore(squareOff)) {
            return new Exit(candle.open(), "AUTO_SQUARE_OFF");
        }
        if (candle.open().compareTo(position.stopLoss()) <= 0) return new Exit(candle.open(), "STOP_LOSS_GAP");
        if (candle.open().compareTo(position.targetPrice()) >= 0) return new Exit(candle.open(), "TAKE_PROFIT_GAP");
        return exitAfterEntry(position, candle);
    }

    private static Exit exitAfterEntry(Position position, MarketCandle candle) {
        if (candle.low().compareTo(position.stopLoss()) <= 0) return new Exit(position.stopLoss(), "STOP_LOSS");
        if (candle.high().compareTo(position.targetPrice()) >= 0) return new Exit(position.targetPrice(), "TAKE_PROFIT");
        return null;
    }

    /** Applies exit slippage and fees, records the trade and returns cash after the exit. */
    private static BigDecimal settle(Position position, Instant exitAt, Exit exit, BigDecimal cash,
                                     ExecutionConfig config, List<BacktestTradeResult> trades) {
        BigDecimal exitPrice = exit.rawPrice().multiply(BigDecimal.ONE.subtract(config.slippageRate()))
                .setScale(6, RoundingMode.HALF_UP);
        BigDecimal quantity = BigDecimal.valueOf(position.quantity());
        BigDecimal exitFee = exitPrice.multiply(quantity).multiply(config.feeRate()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gross = exitPrice.subtract(position.entryPrice()).multiply(quantity).setScale(2, RoundingMode.HALF_UP);
        BigDecimal net = gross.subtract(position.entryFee()).subtract(exitFee).setScale(2, RoundingMode.HALF_UP);
        trades.add(new BacktestTradeResult(position.tradeNumber(), position.entryAt(), exitAt,
                position.entryPrice(), exitPrice, position.quantity(), position.stopLoss(), position.targetPrice(),
                gross, position.entryFee(), exitFee, net, exit.reason()));
        return cash.add(exitPrice.multiply(quantity)).subtract(exitFee).setScale(2, RoundingMode.HALF_UP);
    }

    static LocalDate session(Instant instant) {
        return ZonedDateTime.ofInstant(instant, IST).toLocalDate();
    }

    static LocalTime localTime(Instant instant) {
        return ZonedDateTime.ofInstant(instant, IST).toLocalTime();
    }
}
