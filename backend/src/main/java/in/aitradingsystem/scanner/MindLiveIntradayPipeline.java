package in.aitradingsystem.scanner;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * In-memory, event-driven completed-bar research dispatcher. Fixed roster and bounded
 * FIFO shards preserve per-symbol ordering. A rejected event must be retried by the
 * authorized upstream adapter before later events for that symbol are submitted.
 * No broker authentication, data custody, persistence or order authority is granted here.
 */
public final class MindLiveIntradayPipeline implements AutoCloseable {
    public enum Submission { ACCEPTED, DUPLICATE_OR_OLD, INVALID, GAP, OVERLOADED, CLOSED }
    public record Progress(int capacity, int eligible, int instrumentsEvaluated,
            long accepted, long completed, long failed, long duplicates, long invalid,
            long gaps, long overloaded, long pending, long maxProcessingNanos, boolean closed) {}
    private static final Duration BAR = Duration.ofMinutes(5);
    private final int capacity;
    private final Set<Long> roster;
    private final List<ThreadPoolExecutor> shards;
    private final Consumer<ScanContext> evaluator;
    private final Clock clock;
    private final MindLatencyHistogram queueWait=new MindLatencyHistogram(),closedBarToCompletion=new MindLatencyHistogram();
    private final Map<Long, Instant> lastAccepted = new HashMap<>();
    private final Map<Long, Instant> lastCompleted = new HashMap<>();
    private final Map<Long, Instant> lastFailed = new HashMap<>();
    private long accepted, completed, failed, duplicates, invalid, gaps, overloaded, maxProcessingNanos;
    private final long startedNanos = System.nanoTime();
    private final long[] latencyBuckets = new long[9];
    private static final long[] LATENCY_MS = {1, 5, 10, 25, 50, 100, 250, 1000};
    public record Performance(double completedPerSecond, Long p99UpperBoundMs, long heapUsedBytes, long heapMaxBytes, Double processCpuPercent, long sampleCount,
            MindLatencyHistogram.Snapshot queueWait,MindLatencyHistogram.Snapshot closedBarToCompletion) {}
    private boolean closed;

    public MindLiveIntradayPipeline(int capacity, Set<Long> roster, int workers,
            int queuePerWorker, Consumer<ScanContext> evaluator) {
        this(capacity,roster,workers,queuePerWorker,evaluator,Clock.systemUTC());
    }

    MindLiveIntradayPipeline(int capacity,Set<Long> roster,int workers,
            int queuePerWorker,Consumer<ScanContext> evaluator,Clock clock){
        if (capacity < 1 || capacity > 10000 || roster == null || roster.isEmpty()
                || roster.size() > capacity || roster.stream().anyMatch(id -> id == null || id < 1)
                || workers < 1 || workers > 64 || queuePerWorker < 1 || queuePerWorker > 10000
                || evaluator == null || clock == null) throw new IllegalArgumentException("invalid pipeline configuration");
        this.capacity = capacity;
        this.roster = Set.copyOf(roster);
        this.evaluator = evaluator;
        this.clock = clock;
        this.shards = new ArrayList<>(workers);
        for (int i = 0; i < workers; i++) {
            final int index = i;
            shards.add(new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(queuePerWorker), task -> {
                        var thread = new Thread(task, "mind-live-research-" + index);
                        thread.setDaemon(true);
                        return thread;
                    }, new ThreadPoolExecutor.AbortPolicy()));
        }
    }

    /** Accept only complete, contiguous, fresh NSE five-minute contexts. No tick is fabricated. */
    public Submission submit(ScanContext context) {
        return submit(context,false);
    }

    /** Resume a verified full prefix; stale missed bars are never evaluated as live signals. */
    Submission resumeAfterRecovery(ScanContext context) {
        return submit(context,true);
    }

    private Submission submit(ScanContext context,boolean recoveredPrefix) {
        // Pure validation of immutable input need not hold the admission/completion monitor.
        var prepared = context == null || !roster.contains(context.instrumentId()) ? null
                : IntradayDirectionalResearchScanner.prepare(context);
        return admit(context, prepared, recoveredPrefix);
    }

    private synchronized Submission admit(ScanContext context,
            IntradayDirectionalResearchScanner.PreparedSession prepared,boolean recoveredPrefix) {
        if (closed) return Submission.CLOSED;
        if (prepared == null) {
            invalid++;
            return Submission.INVALID;
        }
        long id = context.instrumentId();
        Instant time = context.candles().getLast().candleTime();
        Instant previous = lastAccepted.get(id);
        if (previous != null && !time.isAfter(previous)) {
            duplicates++;
            return Submission.DUPLICATE_OR_OLD;
        }
        // A new exchange day starts a new prefix; same-session gaps require upstream recovery.
        if (previous != null && previous.atZone(IntradayFinalEntryResearch.INDIA).toLocalDate()
                .equals(time.atZone(IntradayFinalEntryResearch.INDIA).toLocalDate())
                && !previous.plus(BAR).equals(time) && !recoveredPrefix) {
            gaps++;
            return Submission.GAP;
        }
        try {
            long enqueued=System.nanoTime();
            shards.get(Math.floorMod(Long.hashCode(id), shards.size())).execute(() -> evaluate(context,prepared,time,enqueued));
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            overloaded++;
            return Submission.OVERLOADED;
        }
        lastAccepted.put(id, time);
        accepted++;
        return Submission.ACCEPTED;
    }

    private void evaluate(ScanContext context, IntradayDirectionalResearchScanner.PreparedSession prepared,
            Instant time,long enqueued) {
        long start = System.nanoTime();
        queueWait.recordNanos(start-enqueued);
        boolean success = false;
        try {
            if (evaluator instanceof MindLiveResearchEvaluator research) {
                research.acceptPrepared(context,prepared);
            } else {
                evaluator.accept(context);
            }
            success = true;
        } finally {
            Instant finishedAt=clock.instant();
            synchronized (this) {
                long elapsed = System.nanoTime() - start;
                maxProcessingNanos = Math.max(maxProcessingNanos, elapsed);
                int bucket=0;
                while (bucket<LATENCY_MS.length && elapsed>LATENCY_MS[bucket]*1_000_000L) bucket++;
                latencyBuckets[bucket]++;
                if (success) {
                    closedBarToCompletion.recordBetween(time.plus(BAR),finishedAt);
                    completed++;
                    lastCompleted.put(context.instrumentId(), time);
                } else {
                    failed++;
                    lastFailed.put(context.instrumentId(), time);
                }
            }
        }
    }

    /** Pending includes queued and in-flight events. Completion never includes failed evaluations. */
    public synchronized Progress progress() {
        return new Progress(capacity, roster.size(), lastCompleted.size(), accepted, completed,
                failed, duplicates, invalid, gaps, overloaded, accepted - completed - failed,
                maxProcessingNanos, closed);
    }

    /** Distinct successful pipeline completions for the exact requested closed bar,
     * including warm-up. Prior-bar completion cannot count toward current coverage. */
    public record BarCoverage(Instant candleAt,int rosterSize,int completed) {}
    public synchronized BarCoverage coverageAt(Instant candleAt){
        if(candleAt==null)throw new IllegalArgumentException("candle time required");
        int count=(int)lastCompleted.values().stream().filter(candleAt::equals).count();
        return new BarCoverage(candleAt,roster.size(),count);
    }

    /** Read-only roster evidence. A completion is a pipeline receipt, not a trade signal. */
    public record InstrumentActivity(long instrumentId, Instant lastAcceptedAt,
            Instant lastCompletedAt, Instant lastFailedAt, String latestBarState) {}
    public synchronized List<InstrumentActivity> instrumentActivity(Instant candleAt) {
        return roster.stream().sorted().map(id -> {
            Instant a=lastAccepted.get(id), c=lastCompleted.get(id), f=lastFailed.get(id);
            String state=candleAt==null?"NO_CLOSED_BAR":candleAt.equals(c)?"COMPLETED":
                    candleAt.equals(f)?"FAILED":candleAt.equals(a)?"PENDING":"NOT_OBSERVED";
            return new InstrumentActivity(id,a,c,f,state);
        }).toList();
    }

    /** Process-wide JVM resource readings and lifetime completion rate; null means unavailable. */
    public synchronized Performance performance() {
        long n=completed+failed;
        Long p99=null;
        if(n>0){
            long target=(long)Math.ceil(n*.99), sum=0;
            for(int i=0;i<latencyBuckets.length;i++){
                sum+=latencyBuckets[i];
                if(sum>=target){p99=i<LATENCY_MS.length?LATENCY_MS[i]:(maxProcessingNanos+999_999)/1_000_000;break;}
            }
        }
        var heap=java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var os=java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        Double cpu=null;
        if(os instanceof com.sun.management.OperatingSystemMXBean extended){
            double load=extended.getProcessCpuLoad();
            if(load>=0 && Double.isFinite(load)) cpu=100*load;
        }
        double elapsed=Math.max(1e-9,(System.nanoTime()-startedNanos)/1e9);
        return new Performance(completed/elapsed,p99,heap.getUsed(),heap.getMax(),cpu,n,queueWait.snapshot(),closedBarToCompletion.snapshot());
    }

    /** Stop admission and drain accepted work; no silent queue discard. */
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        shards.forEach(ThreadPoolExecutor::shutdown);
    }

    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        if (timeout == null || timeout.isNegative()) throw new IllegalArgumentException("invalid timeout");
        long deadline = System.nanoTime() + timeout.toNanos();
        for (var shard : shards) {
            if (!shard.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) return false;
        }
        return true;
    }
}
