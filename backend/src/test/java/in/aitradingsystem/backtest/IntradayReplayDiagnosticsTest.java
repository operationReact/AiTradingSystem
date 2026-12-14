package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayReplayDiagnosticsTest {
    private static BigDecimal n(String s){return new BigDecimal(s);}
    private static final Instant T=Instant.parse("2026-07-01T04:00:00Z");
    private static final LocalDate DAY=LocalDate.of(2026,7,1);
    private static Trade trade(Direction direction,String entry,String exit,String gross,String fee,ExitReason reason){
        return new Trade(DAY,T,T,T,direction,n(entry),n(exit),n("1"),n("1000"),reason,
                n(gross),n(fee),n(gross).subtract(n(fee)));
    }
    private static void eq(String expected,BigDecimal actual){assertEquals(0,n(expected).compareTo(actual));}
    @Test void normalizesLongAndShortReturnsAndSeparatesFeeErosion(){
        var trades=List.of(trade(Direction.LONG,"100","101","1","2",ExitReason.TARGET),
                trade(Direction.SHORT,"200","198","2","1",ExitReason.AUTO_SQUARE_OFF));
        var s=IntradayReplayDiagnostics.summarize(new Result(Status.COMPLETE,1,3,1,trades,n("3"),n("3"),n("0")));
        assertEquals(2,s.trades());assertEquals(1,s.skippedEntries());
        assertEquals(2,s.grossPositiveTrades());assertEquals(1,s.feeErasedTrades());
        eq("100",s.meanGrossBps());eq("125",s.meanFeeBps());eq("-25",s.meanNetBps());
        eq("599",s.tradedNotionalPerShare());
        assertEquals(1,s.exits().get(ExitReason.TARGET));assertEquals(1,s.exits().get(ExitReason.AUTO_SQUARE_OFF));
        assertEquals(0,s.exits().get(ExitReason.STOP));
    }
    @Test void noTradeMeansUnavailableReturnNotFabricatedZero(){
        var s=IntradayReplayDiagnostics.summarize(new Result(Status.COMPLETE,1,0,0,List.of(),n("0"),n("0"),n("0")));
        assertNull(s.meanGrossBps());assertNull(s.meanFeeBps());assertNull(s.meanNetBps());
        eq("0",s.tradedNotionalPerShare());
        assertEquals(0,s.exits().values().stream().mapToInt(Integer::intValue).sum());
    }
    @Test void rejectsInvalidEntryAndIncompleteReplay(){
        var t=trade(Direction.LONG,"0","1","1","0",ExitReason.TARGET);
        assertThrows(IllegalArgumentException.class,()->IntradayReplayDiagnostics.summarize(
                new Result(Status.COMPLETE,1,1,0,List.of(t),n("1"),n("0"),n("1"))));
        assertThrows(IllegalArgumentException.class,()->IntradayReplayDiagnostics.summarize(
                new Result(Status.INVALID_SESSION,0,0,0,List.of(),n("0"),n("0"),n("0"))));
    }
}
