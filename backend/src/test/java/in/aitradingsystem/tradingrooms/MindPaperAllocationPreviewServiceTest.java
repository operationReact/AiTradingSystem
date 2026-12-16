package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.mind.MindPaperCapitalSnapshotService;
import in.aitradingsystem.mind.MindResearchSelection;
import in.aitradingsystem.risk.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.tradingrooms.MindPaperAllocationPreviewService.*;

class MindPaperAllocationPreviewServiceTest {
    private static final Instant NOW=Instant.parse("2026-12-16T05:00:00Z");
    private final PositionSizingService sizing=new PositionSizingService();
    private final RiskPolicySnapshot policy=new RiskPolicySnapshot(UUID.randomUUID(),1,
            bd("10"),bd("3"),10,bd("1"),bd("5000"),bd("90"),bd("50"),
            20,5,15,true,true,true,bd("0.0005"),BigDecimal.ZERO,"test-fixture");
    private static BigDecimal bd(String value){return new BigDecimal(value);}
    private Account account(long cash,List<Holding> holdings,List<String> blockers){
        var scope=new MindResearchSelection.Scope("owner","room",MindResearchSelection.Mode.PAPER);
        var wallet=new MindPaperCapitalSnapshotService.Snapshot(scope,NOW,NOW,1,
                1000000,cash,0,0,List.of());
        return new Account(wallet,NOW,holdings,blockers);
    }
    private PositionSizeRequest setup(long id,String price,String stop){
        return new PositionSizeRequest(id,"NSE","TEST"+id,bd(price),bd(stop),bd("60"),
                "STR-001",TradingStyle.INTRADAY);
    }
    @Test void cumulativeBudgetIncludesActualMinimumFeesAndNeverDoubleAllocates(){
        var a=account(10000,List.of(),List.of());
        var p=allocate(a,policy,sizing,List.of(setup(1,"40","39"),setup(2,"40","39")),
                Map.of(1L,1,2L,1));
        assertEquals(2,p.allocations().getFirst().quantity());
        assertEquals(8100,p.allocations().getFirst().plannedDebitPaise());
        assertEquals(0,p.allocations().get(1).quantity());
        assertEquals(1900,p.unallocatedCashPaise());
        assertEquals(10000,p.allocations().stream().mapToLong(Allocation::plannedDebitPaise).sum()
                +p.unallocatedCashPaise());
        assertFalse(p.orderDispatchAuthorized());
        assertFalse(p.canAuthorizeCapital());
    }
    @Test void lotSizeAndDuplicateAndExistingExposureAreRespected(){
        var a=account(100000,List.of(new Holding(1,1,4000)),List.of());
        var p=allocate(a,policy,sizing,List.of(setup(1,"40","39"),setup(2,"40","39"),
                setup(2,"40","39")),Map.of(1L,1,2L,5));
        assertEquals("EXISTING_POSITION",p.allocations().getFirst().reason());
        assertTrue(p.allocations().get(1).quantity()>0);
        assertEquals(0,p.allocations().get(1).quantity()%5);
        assertEquals("DUPLICATE_INSTRUMENT",p.allocations().get(2).reason());
        assertTrue(p.unallocatedCashPaise()>=0);
    }
    @Test void blockedAccountAndUnsupportedInstrumentsRemainNonExecutable(){
        var blocked=allocate(account(100000,List.of(),List.of("GLOBAL_ENTRY_HALTED")),
                policy,sizing,List.of(setup(1,"40","39")),Map.of(1L,1));
        assertTrue(blocked.allocations().isEmpty());
        assertEquals(100000,blocked.unallocatedCashPaise());
        var unsupported=allocate(account(100000,List.of(),List.of()),policy,sizing,
                List.of(setup(1,"40","39")),Map.of());
        assertEquals("UNSUPPORTED_OR_INVALID_INSTRUMENT",unsupported.allocations().getFirst().reason());
        assertEquals(0,unsupported.allocations().getFirst().plannedDebitPaise());
    }
    @Test void dailyRealizedLossAndFillLimitsBlockAtExactThreshold(){
        assertTrue(entryRiskBlockers(1000000,new DayRisk(-29999,19),policy).isEmpty());
        assertEquals(List.of("DAILY_REALIZED_LOSS_LIMIT","DAILY_FILL_LIMIT"),
                entryRiskBlockers(1000000,new DayRisk(-30000,20),policy));
        assertEquals(List.of("DAILY_RISK_STATE_UNAVAILABLE"),entryRiskBlockers(0,new DayRisk(0,0),policy));
    }
    @Test void freshMarksAndRemainingFillBudgetAreExplicit(){
        var h=new Holding(1,2,8000);
        var tick=new in.aitradingsystem.marketdata.MarketLastTickStore.LastTick(bd("50"),null,NOW.minusSeconds(2));
        var marks=MindPaperExposureMarks.mark(List.of(h),Map.of(1L,tick),NOW,15);
        assertEquals(0,marks.grossInr().compareTo(bd("100")));
        assertTrue(marks.blockers().isEmpty());
        var stale=MindPaperExposureMarks.mark(List.of(h),Map.of(1L,tick),NOW.plusSeconds(16),15);
        assertNull(stale.grossInr());
        assertEquals(List.of("MARK_UNAVAILABLE:1"),stale.blockers());
        var a=account(100000,List.of(),List.of());
        var p=allocate(a,policy,sizing,List.of(setup(2,"40","39"),setup(3,"40","39")),
                Map.of(2L,1,3L,1),1);
        assertTrue(p.allocations().getFirst().quantity()>0);
        assertEquals("DAILY_FILL_LIMIT",p.allocations().get(1).reason());
    }
    @Test void invalidProtectionDoesNotConsumeBudget(){
        var p=allocate(account(100000,List.of(),List.of()),policy,sizing,
                List.of(setup(1,"40","41"),setup(2,"40","39")),Map.of(1L,1,2L,1));
        assertEquals("INVALID_SETUP_OR_ARITHMETIC",p.allocations().getFirst().reason());
        assertEquals(0,p.allocations().getFirst().plannedDebitPaise());
        assertTrue(p.allocations().get(1).quantity()>0);
        assertEquals(100000,p.unallocatedCashPaise()+p.allocations().get(1).plannedDebitPaise());
    }
}
