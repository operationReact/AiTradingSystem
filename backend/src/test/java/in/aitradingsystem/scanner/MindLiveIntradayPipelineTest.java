package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindLiveIntradayPipelineTest {
    private static final Instant OPEN = Instant.parse("2026-12-14T03:45:00Z");

    private ScanContext context(long id, int bars) {
        var candles = new ArrayList<MarketCandle>();
        var price = BigDecimal.valueOf(100);
        for (int i = 0; i < bars; i++) {
            Instant at = OPEN.plusSeconds(i * 300L);
            candles.add(new MarketCandle(i+1, id, "NSE", "STOCK"+id, "T"+id, null,
                    "FIVE_MINUTE", at, price, price, price, price, 100, "SYNTHETIC",
                    at.plusSeconds(300)));
        }
        return new ScanContext(id, "STOCK"+id, "NSE", "FIVE_MINUTE",
                OPEN.plusSeconds(bars * 300L + 1), candles);
    }

    @Test void twoFull1500InstrumentBurstsPreserveOrderingAndReportActualCompletion() throws Exception {
        var roster = LongStream.rangeClosed(1, 1500).boxed().collect(Collectors.toSet());
        var seen = new ConcurrentHashMap<Long, List<Instant>>();
        try (var pipeline = new MindLiveIntradayPipeline(1500, roster, 8, 512, ctx ->
                seen.computeIfAbsent(ctx.instrumentId(), k -> new ArrayList<>())
                        .add(ctx.candles().getLast().candleTime()))) {
            for (int bars=1; bars<=2; bars++) {
                for (long id : roster) assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,
                        pipeline.submit(context(id, bars)));
            }
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(20)));
            var p = pipeline.progress();
            assertEquals(1500, p.instrumentsEvaluated());
            assertEquals(3000, p.completed());
            assertEquals(0, p.failed());
            assertEquals(0, p.pending());
            assertEquals(0, p.overloaded());
            assertEquals(1500, seen.size());
            for (var times : seen.values()) assertEquals(List.of(OPEN, OPEN.plusSeconds(300)), times);
        }
    }

    @Test void exact500CohortCoverageDoesNotCarryPriorBarCompletionsForward() throws Exception {
        var roster=LongStream.rangeClosed(1,500).boxed().collect(Collectors.toSet());
        try(var pipeline=new MindLiveIntradayPipeline(500,roster,8,512,ctx->{})){
            for(long id:roster)assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(context(id,1)));
            for(long id=1;id<=499;id++)assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(context(id,2)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(20)));
            assertEquals(500,pipeline.progress().instrumentsEvaluated());
            assertEquals(499,pipeline.coverageAt(OPEN.plusSeconds(300)).completed());
            assertEquals(500,pipeline.coverageAt(OPEN.plusSeconds(300)).rosterSize());
            assertEquals(0,pipeline.coverageAt(OPEN.plusSeconds(600)).completed());
            assertEquals(0,pipeline.progress().failed());
            assertEquals(0,pipeline.progress().overloaded());
        }
    }

    @Test void symbolActivityReportsOnlyActualReceiptsForExactBar() throws Exception {
        try(var pipeline=new MindLiveIntradayPipeline(3,java.util.Set.of(1L,2L,3L),1,8,ctx->{
            if(ctx.instrumentId()==2L)throw new IllegalStateException("fixture");
        })){
            assertEquals("NO_CLOSED_BAR",pipeline.instrumentActivity(null).getFirst().latestBarState());
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(context(1,1)));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(context(2,1)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            var rows=pipeline.instrumentActivity(OPEN);
            assertEquals(List.of(1L,2L,3L),rows.stream().map(MindLiveIntradayPipeline.InstrumentActivity::instrumentId).toList());
            assertEquals(List.of("COMPLETED","FAILED","NOT_OBSERVED"),rows.stream().map(MindLiveIntradayPipeline.InstrumentActivity::latestBarState).toList());
            assertEquals(OPEN,rows.getFirst().lastCompletedAt());
            assertEquals(OPEN,rows.get(1).lastFailedAt());
            assertNull(rows.get(1).lastCompletedAt());
            assertNull(rows.getLast().lastAcceptedAt());
            assertTrue(pipeline.instrumentActivity(OPEN.plusSeconds(300)).stream().allMatch(x->x.latestBarState().equals("NOT_OBSERVED")));
        }
    }

    @Test void rejectsUnknownDuplicateGapAndClosedWithoutInflatingProgress() throws Exception {
        try (var pipeline = new MindLiveIntradayPipeline(1500, java.util.Set.of(1L), 1, 4, ctx -> {})) {
            assertEquals(MindLiveIntradayPipeline.Submission.INVALID, pipeline.submit(context(2, 1)));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 1)));
            assertEquals(MindLiveIntradayPipeline.Submission.DUPLICATE_OR_OLD, pipeline.submit(context(1, 1)));
            assertEquals(MindLiveIntradayPipeline.Submission.GAP, pipeline.submit(context(1, 3)));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 2)));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 3)));
            pipeline.close();
            assertEquals(MindLiveIntradayPipeline.Submission.CLOSED, pipeline.submit(context(1, 4)));
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            var p = pipeline.progress();
            assertEquals(3, p.completed());
            assertEquals(1, p.instrumentsEvaluated());
            assertEquals(1, p.invalid());
            assertEquals(1, p.duplicates());
            assertEquals(1, p.gaps());
        }
    }

    @Test void overloadDoesNotAdvanceWatermarkAndCanBeRetried() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondDone = new CountDownLatch(1);
        try (var pipeline = new MindLiveIntradayPipeline(1500, java.util.Set.of(1L), 1, 1, ctx -> {
            if (ctx.candles().size()==1) {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
            }
            if (ctx.candles().size()==2) secondDone.countDown();
        })) {
            try {
                assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 1)));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 2)));
                assertEquals(MindLiveIntradayPipeline.Submission.OVERLOADED, pipeline.submit(context(1, 3)));
                assertEquals(2, pipeline.progress().pending());
                assertEquals(1, pipeline.progress().overloaded());
            } finally { release.countDown(); }
            assertTrue(secondDone.await(5, TimeUnit.SECONDS));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 3)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            assertEquals(3, pipeline.progress().completed());
        }
    }

    @Test void completionAndQueueLatencyAreSeparateFromComputeTime() throws Exception {
        var clock=java.time.Clock.fixed(OPEN.plusSeconds(307),java.time.ZoneOffset.UTC);
        try(var pipeline=new MindLiveIntradayPipeline(1,java.util.Set.of(1L),1,4,ctx->{},clock)){
            assertEquals(0,pipeline.performance().queueWait().samples());
            assertNull(pipeline.performance().closedBarToCompletion().p99UpperBoundMs());
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(context(1,1)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            var p=pipeline.performance();
            assertEquals(1,p.queueWait().samples());
            assertEquals(1,p.closedBarToCompletion().samples());
            assertEquals(7000L,p.closedBarToCompletion().maxMs());
            assertEquals(10000L,p.closedBarToCompletion().p99UpperBoundMs());
        }
    }

    @Test void evaluatorFailureIsNotReportedAsCompletion() throws Exception {
        try (var pipeline = new MindLiveIntradayPipeline(1500, java.util.Set.of(1L), 1, 2,
                ctx -> { throw new IllegalStateException("fixture"); })) {
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(1, 1)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            var p = pipeline.progress();
            assertEquals(1, p.failed());
            assertEquals(0, p.completed());
            assertEquals(0, p.instrumentsEvaluated());
            assertEquals(0, p.pending());
            assertEquals(1,pipeline.performance().queueWait().samples());
            assertEquals(0,pipeline.performance().closedBarToCompletion().samples());
        }
    }

    @Test void realResearchRuleProcesses1500StockSyntheticBurst() throws Exception {
        var roster = LongStream.rangeClosed(1, 1500).boxed().collect(Collectors.toSet());
        var seen = new ConcurrentHashMap<Long, MindLiveResearchEvaluator.Batch>();
        var rule = new MindLiveResearchEvaluator.Rule("STR-002", IntradayDirectionalResearchScanner.Direction.LONG);
        var evaluator = new MindLiveResearchEvaluator(java.util.Set.of(rule), batch -> seen.put(batch.instrumentId(), batch));
        try (var pipeline = new MindLiveIntradayPipeline(1500, roster, 8, 512, evaluator)) {
            for (long id : roster) assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED, pipeline.submit(context(id, 35)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(30)));
            assertEquals(1500, pipeline.progress().completed());
            assertEquals(0, pipeline.progress().failed());
            var performance = pipeline.performance();
            assertEquals(1500, performance.sampleCount());
            assertTrue(performance.completedPerSecond() > 0);
            assertNotNull(performance.p99UpperBoundMs());
            System.out.printf(java.util.Locale.ROOT,
                    "MIND_SYNTHETIC_BENCHMARK samples=%d barsPerSecond=%.2f p99ComputeUpperMs=%d heapUsedBytes=%d heapMaxBytes=%d processCpuPercent=%s%n",
                    performance.sampleCount(),performance.completedPerSecond(),performance.p99UpperBoundMs(),
                    performance.heapUsedBytes(),performance.heapMaxBytes(),performance.processCpuPercent());
            assertEquals(1500, seen.size());
            for (var batch : seen.values()) {
                assertEquals(1, batch.results().size());
                assertEquals(rule, batch.results().getFirst().rule());
                assertEquals(MindLiveResearchEvaluator.Outcome.NO_OBSERVATION, batch.results().getFirst().outcome());
            }
        }
    }

    @Test void preparedAdmissionMatchesStandaloneResearchAndPreservesOriginalSinkContext() throws Exception {
        var rule=new MindLiveResearchEvaluator.Rule("STR-002",IntradayDirectionalResearchScanner.Direction.LONG);
        var expected=new ArrayList<MindLiveResearchEvaluator.Batch>();
        var direct=new MindLiveResearchEvaluator(java.util.Set.of(rule),expected::add);
        var first=context(1,35);
        var next=context(1,36);
        direct.accept(first); direct.accept(next);
        var actual=new ArrayList<MindLiveResearchEvaluator.Batch>();
        var received=new ArrayList<ScanContext>();
        var evaluator=MindLiveResearchEvaluator.withContext(java.util.Set.of(rule),(ctx,batch)->{
            received.add(ctx); actual.add(batch);
        });
        try(var pipeline=new MindLiveIntradayPipeline(1,java.util.Set.of(1L),1,4,evaluator)){
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(first));
            assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,pipeline.submit(next));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            assertEquals(expected,actual);
            assertSame(first,received.getFirst());
            assertSame(next,received.getLast());
            assertEquals(2,pipeline.progress().completed());
            assertEquals(0,pipeline.progress().failed());
        }
    }

    @Test void concurrentIndependentAdmissionsAndCloseKeepExactAccounting() throws Exception {
        var roster=LongStream.rangeClosed(1,100).boxed().collect(Collectors.toSet());
        var seen=new ConcurrentHashMap<Long,Instant>();
        var executor=java.util.concurrent.Executors.newFixedThreadPool(4);
        try(var pipeline=new MindLiveIntradayPipeline(100,roster,4,128,
                ctx->seen.put(ctx.instrumentId(),ctx.candles().getLast().candleTime()))){
            try {
                var jobs=new ArrayList<java.util.concurrent.Future<MindLiveIntradayPipeline.Submission>>();
                for(long id:roster)jobs.add(executor.submit(()->pipeline.submit(context(id,35))));
                for(var job:jobs)assertEquals(MindLiveIntradayPipeline.Submission.ACCEPTED,job.get(10,TimeUnit.SECONDS));
                pipeline.close();
                assertEquals(MindLiveIntradayPipeline.Submission.CLOSED,pipeline.submit(null));
                assertEquals(MindLiveIntradayPipeline.Submission.CLOSED,pipeline.resumeAfterRecovery(context(1,36)));
                assertTrue(pipeline.awaitTermination(Duration.ofSeconds(10)));
                var p=pipeline.progress();
                assertEquals(100,p.accepted());
                assertEquals(100,p.completed());
                assertEquals(0,p.pending());
                assertEquals(0,p.failed());
                assertEquals(0,p.invalid());
                assertEquals(100,seen.size());
                assertEquals(100,pipeline.coverageAt(OPEN.plusSeconds(34*300L)).completed());
            } finally {executor.shutdownNow();}
        }
    }

    @Test void stockRuleReceiptsPreserveActualStrategyOutcomeAndCandleTime(){
        var rule=new MindLiveResearchEvaluator.Rule("STR-002",IntradayDirectionalResearchScanner.Direction.LONG);
        var batches=new ArrayList<MindLiveResearchEvaluator.Batch>();
        var evaluator=new MindLiveResearchEvaluator(java.util.Set.of(rule),batches::add);
        evaluator.accept(context(1,1));
        var receipt=MindLiveRuntime.RuleBatch.from(batches.getFirst());
        assertEquals(OPEN,receipt.candleAt());
        assertEquals(List.of(new MindLiveRuntime.RuleReceipt("STR-002","LONG","WARMING_UP")),receipt.rules());
        evaluator.accept(context(1,35));
        var next=MindLiveRuntime.RuleBatch.from(batches.getLast());
        assertEquals(OPEN.plusSeconds(34*300L),next.candleAt());
        assertEquals("NO_OBSERVATION",next.rules().getFirst().outcome());
    }

    @Test void explicitAllowlistAndWarmupAreDistinguishedFromNoSignal() {
        var rule = new MindLiveResearchEvaluator.Rule("STR-002", IntradayDirectionalResearchScanner.Direction.LONG);
        var results = new ArrayList<MindLiveResearchEvaluator.Batch>();
        var evaluator = new MindLiveResearchEvaluator(java.util.Set.of(rule), results::add);
        evaluator.accept(context(1, 1));
        assertEquals(MindLiveResearchEvaluator.Outcome.WARMING_UP, results.getFirst().results().getFirst().outcome());
        assertThrows(IllegalArgumentException.class, () -> new MindLiveResearchEvaluator(java.util.Set.of(
                new MindLiveResearchEvaluator.Rule("STR-002", IntradayDirectionalResearchScanner.Direction.SHORT)), results::add));
    }
}
