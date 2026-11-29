package in.aitradingsystem.backtest;

import java.time.Instant;

/**
 * A single generic-strategy backtest outcome with the full provenance the research contract requires:
 * strategy version, parameters, dataset version, symbol, as-of universe date, evaluation period, cost
 * assumptions, and an explicit {@code dataSource} label so fixture runs are never mistaken for
 * real-data evidence. This is research output, not a prediction of future performance.
 */
public record GenericBacktestRun(
        String strategyCode,
        String strategyVersion,
        String datasetVersion,
        String symbol,
        String exchange,
        String interval,
        Instant universeAsOf,
        Instant evaluationStart,
        Instant evaluationEnd,
        DataSource dataSource,
        GenericStrategyBacktestEngine.Config costAssumptions,
        BacktestEngineResult result) {

    public enum DataSource { FIXTURE, REAL_DATA }

    public GenericBacktestRun {
        if (strategyCode == null || strategyCode.isBlank()) throw new IllegalArgumentException("strategyCode is required");
        if (strategyVersion == null || strategyVersion.isBlank()) throw new IllegalArgumentException("strategyVersion is required");
        if (datasetVersion == null || datasetVersion.isBlank()) throw new IllegalArgumentException("datasetVersion is required");
        if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("symbol is required");
        if (dataSource == null) throw new IllegalArgumentException("dataSource is required");
        if (costAssumptions == null) throw new IllegalArgumentException("costAssumptions is required");
        if (result == null) throw new IllegalArgumentException("result is required");
    }
}
