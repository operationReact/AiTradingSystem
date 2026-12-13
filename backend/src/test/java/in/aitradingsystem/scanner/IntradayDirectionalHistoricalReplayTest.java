package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.*;
import static in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.Status.*;
import static in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.ExitReason.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.*;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayDirectionalHistoricalReplayTest {
    private final IntradayDirectionalHistoricalReplay replay=new IntradayDirectionalHistoricalReplay();
    private static final LocalDate DATE=LocalDate.parse("2026-10-28");
    private static final BigDecimal ZERO=BigDecimal.ZERO;

    @Test void longEntryOccursOnlyOnNextBarAndPaysCosts(){
        var b=longBars();b.set(21,candle(21,102,109,100,102,1000));
        var req=request(b,LONG,new BigDecimal("10"),new BigDecimal("10"));
        var result=replay.replay(req);assertEquals(COMPLETE,result.status());
        assertEquals(1,result.sessions());assertEquals(1,result.signals());
        assertEquals(1,result.trades().size());var t=result.trades().getFirst();
        assertEquals(OPEN.plusSeconds(21*300),t.signalAt());assertEquals(t.signalAt(),t.entryBar());
        assertEquals(t.entryBar(),t.exitBar());assertEquals(TARGET,t.exitReason());assertEquals(LONG,t.direction());
        eq("102.102",t.entryPrice());eq("107.892",t.exitPrice());eq("5.790",t.grossPnl());
        eq("0.209994",t.fees());eq("5.580006",result.netPnl());
        assertEquals(result,replay.replay(req));
    }
    @Test void shortEntryHasCorrectPnlSign(){
        var b=flat(20);b.add(candle(20,100,100,97,98,1000));
        for(int i=21;i<75;i++)b.add(normal(i,98,1000));
        b.set(21,candle(21,98,99,91,98,1000));
        var result=replay.replay(request(b,SHORT,ZERO,ZERO));
        assertEquals(COMPLETE,result.status());assertEquals(1,result.trades().size());
        var t=result.trades().getFirst();assertEquals(SHORT,t.direction());assertEquals(TARGET,t.exitReason());
        eq("98",t.entryPrice());eq("92",t.exitPrice());eq("6",result.netPnl());
    }
    @Test void ambiguousIntrabarStopAndTargetUsesAdverseExit(){
        var b=longBars();b.set(21,candle(21,102,109,98,102,1000));
        var t=replay.replay(request(b,LONG,ZERO,ZERO)).trades().getFirst();
        assertEquals(STOP,t.exitReason());eq("99",t.exitPrice());eq("-3",t.netPnl());
    }
    @Test void gapBeyondStopAfterEntryExitsAtOpeningPrice(){
        var b=longBars();b.set(22,candle(22,98,103,97,102,1000));
        var t=replay.replay(request(b,LONG,ZERO,ZERO)).trades().getFirst();
        assertEquals(STOP_GAP,t.exitReason());eq("98",t.exitPrice());eq("-4",t.netPnl());
    }
    @Test void entryGapOutsideRiskGeometryIsSkipped(){
        var b=longBars();b.set(21,candle(21,109,110,101,102,1000));
        var r=replay.replay(request(b,LONG,ZERO,ZERO));
        assertEquals(COMPLETE,r.status());assertEquals(1,r.signals());assertEquals(1,r.skippedEntries());
        assertTrue(r.trades().isEmpty());
    }
    @Test void positionsAreClosedAtSquareOffOpenAndNeverCarried(){
        var b=longBars();var r=replay.replay(request(b,LONG,ZERO,ZERO));
        assertEquals(COMPLETE,r.status());assertEquals(1,r.trades().size());
        var t=r.trades().getFirst();assertEquals(AUTO_SQUARE_OFF,t.exitReason());
        assertEquals(OPEN.plusSeconds(72*300),t.exitBar());eq("0",r.netPnl());
    }
    @Test void closesOwnerPrivateShortSessionAtLastContinuousBarOpen(){
        var bars=longBars().subList(0,72);
        var result=replay.replay(new Request("STR-001",LONG,1,"RELIANCE-EQ","UPSTOX_OWNER_PRIVATE",
                List.of(DATE),List.of(new Session(DATE,bars)),ZERO,ZERO));
        assertEquals(COMPLETE,result.status());
        var trade=result.trades().getFirst();
        assertEquals(AUTO_SQUARE_OFF,trade.exitReason());
        assertEquals(OPEN.plusSeconds(71*300L),trade.exitBar());
        assertEquals(INVALID_SESSION,replay.replay(request(bars,LONG,ZERO,ZERO)).status());
    }

    @Test void squareOffUsesOpenBeforeAnyLaterIntrabarPrice(){
        var b=longBars();b.set(72,candle(72,101,110,95,102,1000));
        var t=replay.replay(request(b,LONG,ZERO,ZERO)).trades().getFirst();
        assertEquals(AUTO_SQUARE_OFF,t.exitReason());
        eq("101",t.exitPrice());eq("-1",t.netPnl());
    }
    @Test void signalImmediatelyBeforeCutoffCannotEnterAtCutoff(){
        var b=flat(75);b.set(71,candle(71,100,103,100,102,1000));
        var r=replay.replay(request(b,LONG,ZERO,ZERO));
        assertEquals(COMPLETE,r.status());assertTrue(r.trades().isEmpty());assertEquals(0,r.signals());
    }
    @Test void earlierAlignedCutoffAcceptedButLaterOrUnalignedCutoffRejected(){
        var b=longBars();
        var earlier=new Request("STR-001",LONG,1,"RELIANCE-EQ","fixture",List.of(DATE),
                List.of(new Session(DATE,b)),ZERO,ZERO,java.time.LocalTime.of(14,30));
        var r=replay.replay(earlier);assertEquals(COMPLETE,r.status());
        assertEquals(OPEN.plusSeconds(63*300),r.trades().getFirst().exitBar());
        for(var cutoff:List.of(java.time.LocalTime.of(15,20),java.time.LocalTime.of(15,14),java.time.LocalTime.of(9,15))){
            assertEquals(INVALID_REQUEST,replay.replay(new Request("STR-001",LONG,1,"RELIANCE-EQ","fixture",List.of(DATE),
                List.of(new Session(DATE,b)),ZERO,ZERO,cutoff)).status());
        }
    }
    @Test void signalOnFinalBarCannotFillOvernight(){
        var b=flat(75);b.set(74,candle(74,100,103,100,102,1000));
        var r=replay.replay(request(b,LONG,ZERO,ZERO));
        assertEquals(COMPLETE,r.status());assertTrue(r.trades().isEmpty());assertEquals(0,r.signals());
    }
    @Test void incompleteSessionsAndDuplicateCandlesRejectWholeReplay(){
        var b=longBars();b.removeLast();
        assertEquals(INVALID_SESSION,replay.replay(request(b,LONG,ZERO,ZERO)).status());
        b=longBars();b.set(5,b.get(4));
        assertEquals(INVALID_SESSION,replay.replay(request(b,LONG,ZERO,ZERO)).status());
        b=longBars();b.set(74,normal(74,102,0));
        assertEquals(INVALID_SESSION,replay.replay(request(b,LONG,ZERO,ZERO)).status());
    }
    @Test void missingExpectedCalendarAndUnsupportedExternalRuleFailClosed(){
        var b=longBars();
        assertEquals(INVALID_REQUEST,replay.replay(new Request("STR-001",LONG,1,"RELIANCE-EQ","fixture",
                List.of(),List.of(new Session(DATE,b)),ZERO,ZERO)).status());
        assertEquals(UNSUPPORTED_RULE,replay.replay(new Request("STR-218",SHORT,1,"RELIANCE-EQ","fixture",
                List.of(DATE),List.of(new Session(DATE,b)),ZERO,ZERO)).status());
        assertEquals(INVALID_REQUEST,replay.replay(request(b,LONG,new BigDecimal("-1"),ZERO)).status());
        assertEquals(INVALID_REQUEST,replay.replay(request(b,LONG,ZERO,new BigDecimal("1001"))).status());
    }
    private static ArrayList<MarketCandle> longBars(){
        var b=flat(20);b.add(candle(20,100,103,100,102,1000));
        for(int i=21;i<75;i++)b.add(normal(i,102,1000));return b;
    }
    private static Request request(List<MarketCandle>b,Direction d,BigDecimal fees,BigDecimal slippage){
        return new Request("STR-001",d,1,"RELIANCE-EQ","synthetic test fixture",List.of(DATE),List.of(new Session(DATE,b)),fees,slippage);
    }
    private static void eq(String expected,BigDecimal actual){assertEquals(0,new BigDecimal(expected).compareTo(actual));}
}
