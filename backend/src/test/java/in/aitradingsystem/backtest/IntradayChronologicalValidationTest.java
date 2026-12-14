package in.aitradingsystem.backtest;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.backtest.IntradayChronologicalValidation.Assessment.*;
import in.aitradingsystem.scanner.IntradayDirectionalHistoricalReplay.*;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayChronologicalValidationTest {
    private static final LocalDate START=LocalDate.of(2025,1,1);
    private static List<LocalDate> dates(int n){return START.datesUntil(START.plusDays(n)).toList();}
    private static Result result(List<LocalDate> dates,int perDay,int negativeDay){
        var trades=new ArrayList<Trade>();
        BigDecimal net=BigDecimal.ZERO,gross=BigDecimal.ZERO,fees=BigDecimal.ZERO;
        for(int i=0;i<dates.size();i++)for(int j=0;j<perDay;j++){
            var d=dates.get(i);
            var at=d.atTime(4,0).toInstant(ZoneOffset.UTC).plusSeconds(300L*j);
            BigDecimal p=BigDecimal.valueOf(i==negativeDay?-100:1);
            var g=p.add(BigDecimal.ONE);
            trades.add(new Trade(d,at,at,at,Direction.LONG,BigDecimal.valueOf(100),
                    BigDecimal.valueOf(100).add(g),BigDecimal.ONE,BigDecimal.valueOf(200),
                    ExitReason.SESSION_CLOSE,g,BigDecimal.ONE,p));
            net=net.add(p);gross=gross.add(g);fees=fees.add(BigDecimal.ONE);
        }
        return new Result(Status.COMPLETE,dates.size(),trades.size(),0,trades,gross,fees,net);
    }
    @Test void fiveDisjointFoldsMeetStrongerSampleGates(){
        var d=dates(160);
        var report=IntradayChronologicalValidation.assess(d,60,
                result(d.subList(0,60),9,-1),result(d.subList(60,160),2,-1));
        assertEquals(CONSISTENT_UNCERTIFIED,report.assessment());
        assertEquals(540,report.initialDevelopment().trades());
        assertEquals(200,report.pooledHoldout().trades());
        assertEquals(5,report.folds().size());
        assertEquals(5,report.positiveHoldoutFolds());
        assertEquals(0,BigDecimal.valueOf(100).compareTo(report.pooledHoldout().meanNetBps()));
        for(int i=0;i<5;i++){
            var f=report.folds().get(i);
            assertEquals(60+20*i,f.developmentSessions());
            assertEquals(540+40*i,f.development().trades());
            assertEquals(40,f.holdout().trades());
            assertEquals(f.developmentThrough().plusDays(1),f.holdoutFrom());
            if(i>0)assertEquals(report.folds().get(i-1).holdoutThrough().plusDays(1),f.holdoutFrom());
        }
    }
    @Test void allHoldoutSessionsIncludedWithoutExceedingTenFolds(){
        var d=dates(267);
        var report=IntradayChronologicalValidation.assess(d,60,
                result(d.subList(0,60),9,-1),result(d.subList(60,267),2,-1));
        assertEquals(10,report.folds().size());
        assertEquals(207,report.folds().stream().mapToInt(IntradayChronologicalValidation.Fold::holdoutSessions).sum());
        assertEquals(414,report.pooledHoldout().trades());
        assertEquals(d.getLast(),report.folds().getLast().holdoutThrough());
    }
    @Test void insufficientFoldsOrTradesDoNotPass(){
        var d=dates(80);
        var shortReport=IntradayChronologicalValidation.assess(d,60,
                result(d.subList(0,60),9,-1),result(d.subList(60,80),10,-1));
        assertEquals(INSUFFICIENT_FOLDS,shortReport.assessment());
        var longDates=dates(160);
        var small=IntradayChronologicalValidation.assess(longDates,60,
                result(longDates.subList(0,60),8,-1),result(longDates.subList(60,160),1,-1));
        assertEquals(INSUFFICIENT_TRADE_SAMPLE,small.assessment());
    }
    @Test void losingFoldCannotBeHiddenByProfitableAggregate(){
        var d=dates(160);
        var report=IntradayChronologicalValidation.assess(d,60,
                result(d.subList(0,60),9,-1),result(d.subList(60,160),2,1));
        assertEquals(UNSTABLE_HOLDOUT,report.assessment());
        assertEquals(4,report.positiveHoldoutFolds());
    }
    @Test void rejectsMisplacedTradeAndNonchronologicalDates(){
        var d=dates(160);
        assertThrows(IllegalArgumentException.class,()->IntradayChronologicalValidation.assess(d,60,
                result(d.subList(1,61),1,-1),result(d.subList(60,160),1,-1)));
        var bad=new ArrayList<>(d);bad.set(61,bad.get(60));
        assertThrows(IllegalArgumentException.class,()->IntradayChronologicalValidation.assess(bad,60,
                result(d.subList(0,60),1,-1),result(d.subList(60,160),1,-1)));
    }
}
