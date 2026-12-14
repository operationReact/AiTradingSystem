package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.*;
import in.aitradingsystem.backtest.IntradayEntryRegimeAttribution.Bucket;
import in.aitradingsystem.backtest.IntradayRegimeResearchShortlist.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayRegimeResearchShortlistTest {
    private static BigDecimal bd(int n){return BigDecimal.valueOf(n);}
    private static Bucket b(int trades,int net,int bps){return new Bucket(trades,0,bd(net),bd(bps));}
    private static IntradayReplayDiagnostics.Summary diagnostics(Map<String,Bucket> buckets){
        int n=buckets.values().stream().mapToInt(Bucket::trades).sum();
        return new IntradayReplayDiagnostics.Summary(n,n,0,0,0,bd(0),bd(0),bd(0),bd(0),Map.of(),
                new IntradayEntryRegimeAttribution.Report(IntradayEntryRegimeAttribution.VERSION,buckets));
    }
    private static Metrics metrics(Map<String,Bucket> buckets){
        int n=buckets.values().stream().mapToInt(Bucket::trades).sum();
        BigDecimal net=buckets.values().stream().map(Bucket::netPerShare).reduce(BigDecimal.ZERO,BigDecimal::add);
        return new Metrics(n,0,0,n,bd(0),net,bd(0),net,bd(0),Optional.empty());
    }
    private static Evaluation e(String id,Map<String,Bucket> dev,Map<String,Bucket> hold){
        var a=diagnostics(dev);var b=diagnostics(hold);
        return new Evaluation(id,Direction.LONG,metrics(dev),metrics(hold),a.signals(),b.signals(),a,b);
    }
    private static Batch batch(Evaluation... es){
        return new Batch(Status.COMPLETE_UNCERTIFIED,"FIXTURE-EQ",LocalDate.of(2025,1,1),
                LocalDate.of(2025,6,1),100,80,20,List.of(es),"synthetic");
    }
    @Test void rankingUsesDevelopmentNormalizedReturnsNotNominalPnlOrHoldout(){
        var a=e("A",Map.of("UP_HIGH",b(40,10,8)),Map.of("UP_HIGH",b(20,-1,-1)));
        var c=e("C",Map.of("UP_HIGH",b(40,100,4)),Map.of("UP_HIGH",b(20,500,500)));
        var result=IntradayRegimeResearchShortlist.select(batch(a,c),1,30,10);
        assertEquals(ReportStatus.COMPLETE_UNCERTIFIED,result.status());
        assertEquals(1,result.candidates().size());
        var candidate=result.candidates().getFirst();
        assertEquals("A",candidate.strategyId());
        assertEquals(HoldoutStatus.NON_POSITIVE_NET,candidate.holdoutStatus());
        assertEquals(1,candidate.developmentRank());
    }
    @Test void regimesAreSeparateAndUnknownTrendIsNeverSelected(){
        var a=e("A",Map.of("UP_UNKNOWN",b(30,10,8),"DOWN_LOW",b(30,-1,2),
                "UNKNOWN_UNKNOWN",b(100,100,100),"UP_HIGH",b(29,100,100)),Map.of());
        var c=e("C",Map.of("DOWN_LOW",b(30,10,1),"UP_UNKNOWN",b(30,10,3)),
                Map.of("DOWN_LOW",b(10,1,1),"UP_UNKNOWN",b(9,50,50)));
        var report=IntradayRegimeResearchShortlist.select(batch(a,c),2,30,10);
        assertEquals(List.of("DOWN_LOW","UP_UNKNOWN","UP_UNKNOWN"),report.candidates().stream().map(Candidate::regime).toList());
        assertEquals(List.of("C","A","C"),report.candidates().stream().map(Candidate::strategyId).toList());
        assertEquals(HoldoutStatus.POSITIVE_NET_UNCERTIFIED,report.candidates().get(0).holdoutStatus());
        assertNull(report.candidates().get(1).holdout());
        assertEquals(HoldoutStatus.INSUFFICIENT_TRADES,report.candidates().get(2).holdoutStatus());
    }
    @Test void missingDiagnosticsDoesNotMasqueradeAsNoQualifyingStrategies(){
        var empty=metrics(Map.of());
        var legacy=new Evaluation("A",Direction.LONG,empty,empty,0,0);
        var report=IntradayRegimeResearchShortlist.select(batch(legacy),3,30,10);
        assertEquals(ReportStatus.MISSING_REGIME_EVIDENCE,report.status());
        assertTrue(report.candidates().isEmpty());
    }
    @Test void batchReportAttachesBothShortlists(){
        var a=e("A",Map.of("UP_HIGH",b(30,10,8)),Map.of("UP_HIGH",b(10,2,1)));
        var result=IntradayResearchBatchBacktestService.attachPreliminaryShortlist(batch(a));
        assertNotNull(result.shortlist());
        assertEquals(1,result.regimeShortlist().candidates().size());
    }
}
