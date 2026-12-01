package in.aitradingsystem.backtest;

import in.aitradingsystem.marketdata.HistoricalCandleInterval;
import in.aitradingsystem.scanner.ScannerStrategy;
import java.util.Set;
import in.aitradingsystem.scanner.StrategyRegistry;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Resolves a scanner strategy code to the historical backtest contract.
 *
 * <p>This is the single integration point between the scanner registry and the historical
 * evaluator. It reuses the registered scanner instance through {@link ScannerBacktestAdapter};
 * it never copies strategy logic, so historical, research-scan and PAPER paths share one definition.
 */
@Component
public final class ScannerBacktestCatalog {
    /** A resolved strategy plus its warm-up requirement, taken from the scanner itself. */
    public record Selection(String code, String version, BacktestStrategy strategy, int minimumCandles,
            Set<HistoricalCandleInterval> supportedIntervals) {
        public Selection { supportedIntervals = Set.copyOf(supportedIntervals); }
    }

    private final StrategyRegistry registry;

    public ScannerBacktestCatalog(StrategyRegistry registry) {
        this.registry = registry;
    }

    public Optional<Selection> require(String code) {
        Optional<ScannerStrategy> scanner = registry.require(code);
        return scanner.map(s -> new Selection(s.descriptor().code(), s.descriptor().version(),
                new ScannerBacktestAdapter(s), s.minimumCandles(), s.descriptor().supportedIntervals()));
    }
}
