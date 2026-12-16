package in.aitradingsystem.scanner;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Connects the live event core to existing directional research evaluators.
 * Callers must supply the independently approved rule/direction allowlist.
 * The sink receives research outcomes only; no trading or persistence authority.
 */
public final class MindLiveResearchEvaluator implements Consumer<ScanContext> {
    public record Rule(String strategyId, IntradayDirectionalResearchScanner.Direction direction) {}
    public enum Outcome { WARMING_UP, NO_OBSERVATION, OBSERVATION }
    public record Result(Rule rule, Outcome outcome, IntradayDirectionalResearchScanner.Signal signal) {}
    public record Batch(long instrumentId, Instant candleTime, List<Result> results) {
        public Batch { results = List.copyOf(results); }
    }
    private final IntradayDirectionalResearchScanner scanner = new IntradayDirectionalResearchScanner();
    private final List<Rule> rules;
    private final Map<String, IntradayDirectionalResearchScanner.Definition> definitions;
    private final java.util.function.BiConsumer<ScanContext,Batch> sink;

    public MindLiveResearchEvaluator(Set<Rule> allowed, Consumer<Batch> sink) {
        this(allowed,sink==null?null:(context,batch)->sink.accept(batch));
    }
    public static MindLiveResearchEvaluator withContext(Set<Rule> allowed,
            java.util.function.BiConsumer<ScanContext,Batch> sink) {
        return new MindLiveResearchEvaluator(allowed,sink);
    }

    private MindLiveResearchEvaluator(Set<Rule> allowed,java.util.function.BiConsumer<ScanContext,Batch> sink) {
        if (allowed == null || allowed.isEmpty() || sink == null)
            throw new IllegalArgumentException("explicit research allowlist and sink required");
        definitions = scanner.definitions().stream().collect(Collectors.toUnmodifiableMap(
                IntradayDirectionalResearchScanner.Definition::strategyId, d -> d));
        for (Rule rule : allowed) {
            var def = rule == null ? null : definitions.get(rule.strategyId());
            if (def == null || rule.direction() == null || !def.directions().contains(rule.direction()))
                throw new IllegalArgumentException("unsupported research rule or direction");
        }
        this.rules = allowed.stream().sorted(java.util.Comparator.comparing(Rule::strategyId)
                .thenComparing(Rule::direction)).toList();
        this.sink = sink;
    }

    @Override public void accept(ScanContext context) {
        // Share one validated immutable prefix across every allowed rule/direction.
        var prepared = IntradayDirectionalResearchScanner.prepare(context);
        if (prepared == null) throw new IllegalArgumentException("invalid research context");
        acceptPrepared(context,prepared);
    }

    // Package-only: the pipeline supplies the same immutable validated input it admitted.
    void acceptPrepared(ScanContext context, IntradayDirectionalResearchScanner.PreparedSession prepared) {
        var results = new ArrayList<Result>(rules.size());
        for (Rule rule : rules) {
            if (prepared.size() < definitions.get(rule.strategyId()).minimumCandles()) {
                results.add(new Result(rule, Outcome.WARMING_UP, null));
                continue;
            }
            var reading = scanner.evaluatePrepared(rule.strategyId(), rule.direction(), prepared);
            switch (reading.status()) {
                case OBSERVATION -> results.add(new Result(rule, Outcome.OBSERVATION, reading.signal().orElseThrow()));
                case NO_OBSERVATION -> results.add(new Result(rule, Outcome.NO_OBSERVATION, null));
                default -> throw new IllegalStateException("research evaluator rejected context or failed");
            }
        }
        // No partial batch is published when a rule fails. The sink must be thread-safe.
        sink.accept(context,new Batch(context.instrumentId(), prepared.candleTime(), results));
    }
}
