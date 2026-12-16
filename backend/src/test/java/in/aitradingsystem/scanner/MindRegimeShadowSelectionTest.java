package in.aitradingsystem.scanner;

import in.aitradingsystem.backtest.IntradayEntryRegimeAttribution;
import in.aitradingsystem.backtest.IntradayEntryRegimeAttribution.Bucket;
import in.aitradingsystem.backtest.IntradayReplayDiagnostics;
import in.aitradingsystem.backtest.IntradayResearchBatchBacktestService.*;
import in.aitradingsystem.backtest.IntradayRegimeResearchShortlist.HoldoutStatus;
import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.MindRegimeShadowSelection.Status.*;

class MindRegimeShadowSelectionTest {
    private static final Instant OPEN=Instant.parse("2026-12-16T03:45:00Z");
    private static final Instant AVAILABLE=Instant.parse("2026-12-15T10:00:00Z");
    private final MindRegimeShadowSelection shadow=new MindRegimeShadowSelection();
    private static BigDecimal bd(long n){return BigDecimal.valueOf(n);}
    private static ScanContext context(int count,int step,boolean future){
        var bars=new ArrayList<MarketCandle>();
        var cutoff=OPEN.plusSeconds(count*300L+1);
        for(int i=0;i<count;i++){
            var at=OPEN.plusSeconds(i*300L);
            var price=bd(100+i*step);
            bars.add(new MarketCandle(i+1,1,"NSE","TEST-EQ","1",null,"FIVE_MINUTE",at,
                    price,price,price,price,100,"fixture",future?cutoff.plusSeconds(1):at.plusSeconds(300)));
        }
        return new ScanContext(1,"TEST-EQ","NSE","FIVE_MINUTE",cutoff,bars);
    }
    private static Metrics metrics(Bucket b){
        int count=b==null?0:b.trades();
        return new Metrics(count,0,0,count,bd(0),b==null?bd(0):b.netPerShare(),bd(0),
                b==null?bd(0):b.netPerShare(),bd(0),Optional.empty());
    }
    private static IntradayReplayDiagnostics.Summary diagnostics(Bucket b){
        int count=b==null?0:b.trades();
        return new IntradayReplayDiagnostics.Summary(count,count,0,0,0,bd(0),bd(0),bd(0),bd(0),Map.of(),
                new IntradayEntryRegimeAttribution.Report(IntradayEntryRegimeAttribution.VERSION,
                        b==null?Map.of():Map.of("UP_UNKNOWN",b)));
    }
    private static Batch batch(){
        var evaluations=new ArrayList<Evaluation>();
        for(var def:new IntradayDirectionalResearchScanner().definitions())for(var d:def.directions()){
            boolean first=def.strategyId().equals("STR-002");
            boolean second=def.strategyId().equals("STR-003");
            var dev=first?new Bucket(40,20,bd(20),bd(8)):second?new Bucket(40,20,bd(10),bd(4)):null;
            var hold=first?new Bucket(20,0,bd(-2),bd(-1)):second?new Bucket(20,20,bd(10),bd(9)):null;
            evaluations.add(new Evaluation(def.strategyId(),d,metrics(dev),metrics(hold),
                    dev==null?0:dev.trades(),hold==null?0:hold.trades(),diagnostics(dev),diagnostics(hold)));
        }
        return new Batch(Status.COMPLETE_UNCERTIFIED,"TEST-EQ",LocalDate.of(2026,6,1),LocalDate.of(2026,12,14),
                100,80,20,evaluations,"synthetic");
    }
    @Test void usesExactRegimeAndFrozenDevelopmentRankEvenWhenHoldoutDisagrees(){
        var r=shadow.compare(context(13,1,false),batch(),AVAILABLE);
        assertEquals(COMPLETE_UNCERTIFIED,r.status());
        assertEquals("UP_UNKNOWN",r.regime());
        assertEquals(IntradayEntryRegimeAttribution.VERSION,r.methodology());
        assertEquals(List.of("STR-002","STR-003"),r.candidates().stream().map(MindRegimeShadowSelection.Candidate::strategyId).toList());
        assertEquals(List.of(HoldoutStatus.NON_POSITIVE_NET,HoldoutStatus.POSITIVE_NET_UNCERTIFIED),
                r.candidates().stream().map(MindRegimeShadowSelection.Candidate::holdoutStatus).toList());
        assertEquals(IntradayDirectionalResearchScanner.Direction.LONG,r.candidates().getFirst().direction());
        assertTrue(shadow.compare(context(13,-1,false),batch(),AVAILABLE).candidates().isEmpty());
        assertTrue(shadow.compare(context(25,1,false),batch(),AVAILABLE).candidates().isEmpty());
    }
    @Test void noCandidateOnWarmupFutureCandleOrFutureEvidence(){
        assertEquals(UNKNOWN_TREND,shadow.compare(context(12,1,false),batch(),AVAILABLE).status());
        assertEquals(INVALID_CONTEXT,shadow.compare(context(13,1,true),batch(),AVAILABLE).status());
        var c=context(13,1,false);
        assertEquals(EVIDENCE_UNAVAILABLE,shadow.compare(c,batch(),c.evaluatedAt().plusSeconds(1)).status());
        assertEquals(EVIDENCE_UNAVAILABLE,shadow.compare(c,null,AVAILABLE).status());
    }
    @Test void rejectsIncompleteAndWrongSymbolBatches(){
        var b=batch();
        var incomplete=new Batch(b.status(),b.symbol(),b.from(),b.to(),b.sessions(),b.developmentSessions(),b.holdoutSessions(),
                b.evaluations().subList(1,b.evaluations().size()),b.reason());
        var wrong=new Batch(b.status(),"OTHER-EQ",b.from(),b.to(),b.sessions(),b.developmentSessions(),b.holdoutSessions(),b.evaluations(),b.reason());
        assertEquals(EVIDENCE_UNAVAILABLE,shadow.compare(context(13,1,false),incomplete,AVAILABLE).status());
        assertEquals(EVIDENCE_UNAVAILABLE,shadow.compare(context(13,1,false),wrong,AVAILABLE).status());
    }
}
