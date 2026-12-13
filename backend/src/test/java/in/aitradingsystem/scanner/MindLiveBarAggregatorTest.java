package in.aitradingsystem.scanner;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindLiveBarAggregatorTest {
    private static final Instant OPEN = Instant.parse("2026-12-14T03:45:00Z");
    private static BigDecimal p(int n) { return BigDecimal.valueOf(n); }
    private MindLiveBarAggregator.Minute minute(long id, int i) {
        var at = OPEN.plusSeconds(i*60L);
        return new MindLiveBarAggregator.Minute(id,at,p(100+i),p(110+i),p(90+i),
                p(105+i),100+i,at.plusSeconds(61));
    }
    private MindLiveBarAggregator aggregator(MindLiveIntradayPipeline pipeline) {
        return new MindLiveBarAggregator(Map.of(1L,
                new MindLiveBarAggregator.Listing(1,"STOCK1","T1",UUID.randomUUID())),pipeline);
    }

    @Test void aggregatesFiveFinalizedMinutesAndPreservesSessionPrefix() throws Exception {
        var contexts = new CopyOnWriteArrayList<ScanContext>();
        try (var pipeline = new MindLiveIntradayPipeline(1500,Set.of(1L),2,16,contexts::add)) {
            var a = aggregator(pipeline);
            for (int i=0;i<10;i++) assertEquals(i%5==4 ? MindLiveBarAggregator.Result.SUBMITTED
                    : MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,i)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            assertEquals(2,contexts.size());
            assertEquals(1,contexts.getFirst().candles().size());
            var b = contexts.getLast().candles().getFirst();
            assertEquals(OPEN,b.candleTime());
            assertEquals(p(100),b.open());
            assertEquals(p(114),b.high());
            assertEquals(p(90),b.low());
            assertEquals(p(109),b.close());
            assertEquals(510,b.volume());
            assertEquals(2,contexts.getLast().candles().size());
        }
    }

    @Test void missingMinutePreventsSubmissionUntilRecovered() throws Exception {
        var contexts = new CopyOnWriteArrayList<ScanContext>();
        try (var pipeline = new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,contexts::add)) {
            var a = aggregator(pipeline);
            assertEquals(MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,0)));
            assertEquals(MindLiveBarAggregator.Result.GAP,a.accept(minute(1,2)));
            assertEquals(0,pipeline.progress().accepted());
            assertEquals(MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,1)));
            assertEquals(MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,2)));
            assertEquals(MindLiveBarAggregator.Result.DUPLICATE,a.accept(minute(1,2)));
            assertEquals(MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,3)));
            assertEquals(MindLiveBarAggregator.Result.SUBMITTED,a.accept(minute(1,4)));
            pipeline.close();
            assertTrue(pipeline.awaitTermination(Duration.ofSeconds(5)));
            assertEquals(1,a.gapEvents());
            assertEquals(1,contexts.size());
        }
    }

    @Test void rejectsUnfinalizedUnknownAndConflictingMinute() {
        try (var pipeline = new MindLiveIntradayPipeline(1500,Set.of(1L),1,16,ctx -> {})) {
            var a = aggregator(pipeline);
            assertEquals(MindLiveBarAggregator.Result.INVALID,a.accept(minute(2,0)));
            assertEquals(MindLiveBarAggregator.Result.INVALID,a.accept(new MindLiveBarAggregator.Minute(
                    1,OPEN,p(100),p(110),p(90),p(105),100,OPEN.plusSeconds(59))));
            assertEquals(MindLiveBarAggregator.Result.BUFFERED,a.accept(minute(1,0)));
            assertEquals(MindLiveBarAggregator.Result.INVALID,a.accept(new MindLiveBarAggregator.Minute(
                    1,OPEN,p(100),p(110),p(90),p(106),100,OPEN.plusSeconds(61))));
            assertEquals(3,a.invalidEvents());
            assertEquals(0,pipeline.progress().accepted());
        }
    }
}
