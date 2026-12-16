package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Offline compute-only stress test; never opens a broker connection or places orders. */
class MindFullRosterBenchmarkTest {
    private static final Instant OPEN = Instant.parse("2026-12-14T03:45:00Z");

    @Test void fullRosterAllSupportedDirectionsAtTwoConsecutiveBarCloses() throws Exception {
        var roster = LongStream.rangeClosed(1, 1500).boxed().collect(Collectors.toSet());
        var definitions = new IntradayDirectionalResearchScanner().definitions();
        assertEquals(75, definitions.size());
        var rules = definitions.stream().flatMap(d -> d.directions().stream()
                .map(direction -> new MindLiveResearchEvaluator.Rule(d.strategyId(), direction)))
                .collect(Collectors.toSet());
        var receipts = new AtomicLong();
        var evaluated = new AtomicLong();
        var warming = new AtomicLong();
        var evaluator = new MindLiveResearchEvaluator(rules, batch -> {
            if (batch.results().size() != rules.size()) throw new IllegalStateException("partial batch");
            receipts.incrementAndGet();
            for (var result : batch.results()) {
                if (result.outcome() == MindLiveResearchEvaluator.Outcome.WARMING_UP) warming.incrementAndGet();
                else evaluated.incrementAndGet();
            }
        });
        // Same worker/shard geometry as the production runtime.
        try (var pipeline = new MindLiveIntradayPipeline(1500, roster, 8, 512, evaluator)) {
            long started = System.nanoTime();
            // The 75th bar closes at 15:30 IST, outside the live entry window.
            for (int bars : new int[]{73,74}) {
                for (long id : roster)
                    assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(id,bars)));
            }
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(120)), "full-roster drain timed out");
            long elapsed = System.nanoTime() - started;
            var p = pipeline.progress();
            var perf = pipeline.performance();
            assertEquals(3000,p.completed());
            assertEquals(1500,p.instrumentsEvaluated());
            assertEquals(0,p.failed());
            assertEquals(0,p.overloaded());
            assertEquals(0,p.pending());
            assertEquals(0,p.invalid());
            assertEquals(0,p.gaps());
            assertEquals(0,p.duplicates());
            assertEquals(1500,pipeline.coverageAt(OPEN.plusSeconds(73*300L)).completed());
            assertEquals(3000,receipts.get());
            assertEquals(3000L*rules.size(),evaluated.get()+warming.get());
            assertTrue(evaluated.get()>0);
            assertEquals(3000,perf.queueWait().samples());
            System.out.printf(Locale.ROOT,
                    "MIND_FULL_ROSTER_BENCHMARK stocks=1500 bars=3000 definitions=%d directions=%d evaluated=%d warming=%d elapsedMs=%.2f barsPerSecond=%.2f p99ComputeUpperMs=%s p99QueueUpperMs=%s failures=%d overloaded=%d heapUsedBytes=%d%n",
                    definitions.size(),rules.size(),evaluated.get(),warming.get(),elapsed/1e6,
                    3000.0e9/elapsed,perf.p99UpperBoundMs(),perf.queueWait().p99UpperBoundMs(),
                    p.failed(),p.overloaded(),perf.heapUsedBytes());
        }
    }

    private ScanContext context(long id,int bars) {
        var candles = new ArrayList<MarketCandle>();
        for (int i=0;i<bars;i++) {
            var at = OPEN.plusSeconds(i*300L);
            var price = BigDecimal.valueOf(10000 + id%101 + i*2 + (i%7)*3,2);
            candles.add(new MarketCandle(i+1,id,"NSE","STOCK"+id,"T"+id,null,
                    "FIVE_MINUTE",at,price,price,price,price,100+i,"SYNTHETIC",at.plusSeconds(300)));
        }
        return new ScanContext(id,"STOCK"+id,"NSE","FIVE_MINUTE",OPEN.plusSeconds(bars*300L+1),candles);
    }
}
