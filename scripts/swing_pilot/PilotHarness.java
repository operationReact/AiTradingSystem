import in.aitradingsystem.backtest.*;
import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public class PilotHarness {
    static BigDecimal bd(String v) { return new BigDecimal(v); }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: PilotHarness <ohlcv.csv>");
        Path csv = Path.of(args[0]);
        UUID cat = UUID.fromString("5dc1457a-ebee-4f04-8f16-e5defb6546a4");
        List<MarketCandle> candles = new ArrayList<>();
        long id = 1;
        LocalDate previousDate = null;
        for (String line : Files.readAllLines(csv)) {
            if (line.isBlank()) continue;
            String[] f = line.split(",");
            if (f.length != 6) throw new IllegalArgumentException("expected six CSV columns: date,open,high,low,close,volume");
            LocalDate d = LocalDate.parse(f[0]);
            if (previousDate != null && !d.isAfter(previousDate)) {
                throw new IllegalArgumentException("CSV dates must be unique and strictly chronological");
            }
            previousDate = d;
            Instant t = d.minusDays(1).atTime(18, 30).toInstant(ZoneOffset.UTC); // IST midnight, stored as prior day 18:30Z
            candles.add(new MarketCandle(id++, 417378L, "NSE", "RELIANCE-EQ", "2885", cat, "ONE_DAY", t,
                    bd(f[1]), bd(f[2]), bd(f[3]), bd(f[4]), Long.parseLong(f[5]), "ANGEL_ONE_SMARTAPI", t));
        }
        Instant evalStart = LocalDate.parse("2025-12-01").atStartOfDay().minusHours(5).minusMinutes(30).toInstant(ZoneOffset.UTC);
        GenericStrategyBacktestEngine engine = new GenericStrategyBacktestEngine();
        GenericStrategyBacktestEngine.Config config = new GenericStrategyBacktestEngine.Config(
                bd("30000"), bd("2"), bd("0.0003"), bd("0.0010"), bd("0.0005"), 100000L);
        List<ScannerStrategy> strategies = List.of(
                new SwingDonchianBreakoutStrategy(), new SwingEmaPullbackStrategy(), new SwingRsi2MeanReversionStrategy(),
                new SwingMacdCrossStrategy(), new SwingBollingerReversionStrategy(), new SwingNewHighVolumeStrategy(),
                new SwingGoldenRegimePullbackStrategy(), new SwingAtrTrendStrategy(), new SwingRsiMomentumStrategy(),
                new SwingSupertrendFlipStrategy(), new SwingAdxDiCrossStrategy(), new SwingStochasticMomentumStrategy(),
                new SwingCmfZeroCrossStrategy(), new SwingMfiReclaimStrategy(), new SwingKeltnerLowerReclaimStrategy(),
                new SwingEmaCrossStrategy(), new SwingWeekHigh52BreakoutStrategy(), new SwingIchimokuCloudBreakoutStrategy(),
                new SwingParabolicSarFlipStrategy());
        System.out.println("code\tversion\tevaluation_bars\tentry_window_candidates\ttrades\twins\tlosses\tnet_pnl\ttotal_return\tmax_drawdown\tfees");
        for (ScannerStrategy s : strategies) {
            int signals = 0;
            for (int entryIndex = 1; entryIndex < candles.size(); entryIndex++) {
                MarketCandle entryCandle = candles.get(entryIndex);
                if (entryCandle.candleTime().isBefore(evalStart)) continue;
                // Count the same prior-completed-bar candidates that could enter on this in-window bar.
                // This is a raw candidate count; the engine may still reject liquidity/bracket/overlap.
                int completedBars = entryIndex;
                if (completedBars < s.minimumCandles()) continue;
                MarketCandle signalCandle = candles.get(entryIndex - 1);
                ScanContext ctx = new ScanContext(417378L, "RELIANCE-EQ", "NSE", "ONE_DAY",
                        signalCandle.candleTime().plusSeconds(6 * 3600), new ArrayList<>(candles.subList(0, entryIndex)));
                if (s.evaluate(ctx).isPresent()) signals++;
            }
            GenericBacktestRun run = engine.evaluate(new ScannerBacktestAdapter(s), candles, config, evalStart,
                    "reliance-417378-ohlcv-v1", evalStart, GenericBacktestRun.DataSource.REAL_DATA);
            BacktestEngineResult r = run.result();
            System.out.printf("%s\t%s\t%d\t%d\t%d\t%d\t%d\t%s\t%s\t%s\t%s%n", run.strategyCode(), run.strategyVersion(),
                    r.candlesEvaluated(), signals, r.tradeCount(), r.winningTrades(), r.losingTrades(),
                    r.netPnl(), r.totalReturnPercent(), r.maxDrawdownPercent(), r.totalFees());
        }
    }
}
