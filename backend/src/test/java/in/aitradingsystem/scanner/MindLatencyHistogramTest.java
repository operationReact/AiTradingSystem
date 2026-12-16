package in.aitradingsystem.scanner;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindLatencyHistogramTest {
    @Test void unavailableIsNotZeroAndBadTimestampsDoNotPollutePercentiles(){
        var h=new MindLatencyHistogram();
        assertNull(h.snapshot().p99UpperBoundMs());
        var at=Instant.parse("2026-12-16T03:45:00Z");
        h.recordBetween(null,at);
        h.recordBetween(at,at.minusMillis(1));
        h.recordNanos(-1);
        assertEquals(3,h.snapshot().invalid());
        assertEquals(0,h.snapshot().samples());
        assertNull(h.snapshot().maxMs());
        h.recordBetween(at,at);
        assertEquals(1,h.snapshot().samples());
        assertEquals(0L,h.snapshot().maxMs());
    }
    @Test void boundedQuantilesAndOverflowUseActualMaximum(){
        var h=new MindLatencyHistogram();
        for(int i=0;i<95;i++)h.recordNanos(4_000_001);
        for(int i=0;i<4;i++)h.recordNanos(7_000_000_000L);
        h.recordNanos(75_000_000_001L);
        var s=h.snapshot();
        assertEquals(100,s.samples());
        assertEquals(5L,s.p50UpperBoundMs());
        assertEquals(5L,s.p95UpperBoundMs());
        assertEquals(10000L,s.p99UpperBoundMs());
        assertEquals(75001L,s.maxMs());
        var overflow=new MindLatencyHistogram();
        overflow.recordNanos(75_000_000_001L);
        assertEquals(75001L,overflow.snapshot().p99UpperBoundMs());
    }
}
