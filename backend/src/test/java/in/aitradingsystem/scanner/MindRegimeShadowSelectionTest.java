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
    @Test void actualBreakoutMustAgreeWithFrozenPositiveEvidenceBeforeResearchMatch(){
        var flat=context(13,0,false);
        var bars=new ArrayList<>(flat.candles());
        var last=bars.getLast();
        bars.set(12,new MarketCandle(last.id(),last.instrumentId(),last.exchange(),last.tradingSymbol(),
                last.symbolToken(),last.catalogueVersion(),last.interval(),last.candleTime(),
                bd(100),bd(105),bd(100),bd(104),200,last.source(),last.fetchedAt()));
        var current=new ScanContext(flat.instrumentId(),flat.tradingSymbol(),flat.exchange(),flat.interval(),
                flat.evaluatedAt(),bars);
        var original=batch();
        var evaluations=new ArrayList<Evaluation>();
        for(var e:original.evaluations()){
            boolean match=e.strategyId().equals("STR-048")&&e.direction()==IntradayDirectionalResearchScanner.Direction.LONG;
            var dev=match?new Bucket(40,20,bd(20),bd(8)):null;
            var hold=match?new Bucket(20,12,bd(10),bd(4)):null;
            evaluations.add(new Evaluation(e.strategyId(),e.direction(),metrics(dev),metrics(hold),
                    dev==null?0:dev.trades(),hold==null?0:hold.trades(),diagnostics(dev),diagnostics(hold)));
        }
        var evidence=new Batch(original.status(),original.symbol(),original.from(),original.to(),original.sessions(),
                original.developmentSessions(),original.holdoutSessions(),evaluations,original.reason());
        var result=shadow.compare(current,evidence,AVAILABLE);
        assertEquals("UP_UNKNOWN",result.regime());
        assertEquals(MindRegimeShadowSelection.Posture.RESEARCH_ONLY_MATCH,result.posture());
        assertFalse(result.orderDispatchAuthorized());
        var candidate=result.candidates().getFirst();
        assertEquals("STR-048",candidate.strategyId());
        assertEquals(1,candidate.developmentRank());
        assertEquals(bd(8),candidate.developmentMeanNetBps());
        assertEquals(40,candidate.developmentTrades());
        assertEquals(bd(4),candidate.holdoutMeanNetBps());
        assertEquals(20,candidate.holdoutTrades());
        assertEquals(IntradayDirectionalResearchScanner.Status.OBSERVATION,candidate.currentStatus());
        assertEquals(MindRegimeShadowSelection.Match.SHADOW_MATCH_UNCERTIFIED,candidate.match());
        assertEquals(MindRegimeShadowSelection.Posture.NO_OPPORTUNITY,shadow.compare(context(13,1,false),evidence,AVAILABLE).posture());
    }
    @Test void conflictingDirectionsAndWeakEvidenceNeverConferOrderAuthority(){
        var longMatch=new MindRegimeShadowSelection.Candidate("STR-048",IntradayDirectionalResearchScanner.Direction.LONG,
                1,HoldoutStatus.POSITIVE_NET_UNCERTIFIED,bd(8),40,bd(4),20,IntradayDirectionalResearchScanner.Status.OBSERVATION,
                MindRegimeShadowSelection.Match.SHADOW_MATCH_UNCERTIFIED);
        var shortMatch=new MindRegimeShadowSelection.Candidate("STR-048",IntradayDirectionalResearchScanner.Direction.SHORT,
                2,HoldoutStatus.POSITIVE_NET_UNCERTIFIED,bd(4),40,bd(3),20,IntradayDirectionalResearchScanner.Status.OBSERVATION,
                MindRegimeShadowSelection.Match.SHADOW_MATCH_UNCERTIFIED);
        var weak=new MindRegimeShadowSelection.Candidate("STR-002",IntradayDirectionalResearchScanner.Direction.LONG,
                1,HoldoutStatus.NON_POSITIVE_NET,bd(8),40,bd(-1),20,IntradayDirectionalResearchScanner.Status.OBSERVATION,
                MindRegimeShadowSelection.Match.HOLDOUT_NOT_POSITIVE);
        assertEquals(MindRegimeShadowSelection.Posture.CONFLICTING_DIRECTIONS,
                MindRegimeShadowSelection.posture(List.of(longMatch,shortMatch)));
        assertEquals(MindRegimeShadowSelection.Posture.NO_OPPORTUNITY,MindRegimeShadowSelection.posture(List.of(weak)));
        assertFalse(new MindRegimeShadowSelection.Reading(COMPLETE_UNCERTIFIED,"UP_UNKNOWN",
                IntradayEntryRegimeAttribution.VERSION,List.of(longMatch,shortMatch),
                MindRegimeShadowSelection.Posture.CONFLICTING_DIRECTIONS).orderDispatchAuthorized());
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
