package in.aitradingsystem.paper;

import in.aitradingsystem.domain.ProductType;
import in.aitradingsystem.marketdata.MindEquityDataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.paper.PaperTickProtectionEvaluator.Status.*;

class PaperTickProtectionEvaluatorTest {
    private static final Instant NOW=Instant.parse("2026-12-16T04:32:00Z");
    private static final Duration AGE=Duration.ofSeconds(2);
    private final PaperTickProtectionEvaluator evaluator=new PaperTickProtectionEvaluator();

    private static BigDecimal bd(String value){return value==null?null:new BigDecimal(value);}
    private static AutomatedPaperPositionRepository.MonitoredPosition position(String stop,String target,String trailing){
        return new AutomatedPaperPositionRepository.MonitoredPosition(1L,"NSE","TEST",
                ProductType.values()[0],10,bd(stop),bd(target),bd(trailing),
                trailing==null?null:bd("105"),trailing==null?null:NOW.minusSeconds(20),
                trailing==null?null:bd("102.9"),bd("100"),NOW.minusSeconds(30),NOW.minusSeconds(30));
    }
    private static MindEquityDataSource.Tick tick(long id,String key,String price,Instant traded){
        return new MindEquityDataSource.Tick(id,key,traded,traded,traded,bd(price),100L);
    }
    private PaperTickProtectionEvaluator.Reading read(AutomatedPaperPositionRepository.MonitoredPosition p,String price){
        return evaluator.evaluate(p,"KEY",tick(1L,"KEY",price,NOW),NOW,AGE);
    }

    @Test void exactStopAndTargetThresholdsReactWithoutAnyCandle(){
        var p=position("97","105",null);
        assertEquals(STOP_LOSS,read(p,"97").status());
        assertEquals(STOP_LOSS,read(p,"96").status());
        assertEquals(NO_TRIGGER,read(p,"97.01").status());
        assertEquals(NO_TRIGGER,read(p,"104.99").status());
        assertEquals(TARGET,read(p,"105").status());
        assertEquals(TARGET,read(p,"106").status());
        assertFalse(read(p,"100").triggered());
    }

    @Test void preservesExistingFixedStopTargetTrailingPriority(){
        var p=position("97","108","2");
        assertEquals(STOP_LOSS,read(p,"96").status());
        assertEquals(TARGET,read(p,"108").status());
        assertEquals(TRAILING_STOP,read(p,"102.9").status());
        assertEquals(NO_TRIGGER,read(p,"103").status());
        assertEquals(NO_TRIGGER,read(p,"107").status());
        // A higher observed tick does not silently mutate persisted trailing protection.
        assertEquals(NO_TRIGGER,read(p,"103").status());
        assertEquals(bd("105"),p.highWaterMark());
    }

    @Test void rejectsUnknownIdentityInvalidPriceAndFutureOrReversedTimestamps(){
        var p=position("97","105",null);
        assertEquals(INVALID,evaluator.evaluate(p,"KEY",tick(2,"KEY","96",NOW),NOW,AGE).status());
        assertEquals(INVALID,evaluator.evaluate(p,"KEY",tick(1,"OTHER","96",NOW),NOW,AGE).status());
        assertEquals(INVALID,read(p,"0").status());
        assertEquals(INVALID,read(p,"-1").status());
        assertEquals(INVALID,evaluator.evaluate(p,"KEY",tick(1,"KEY","96",NOW.plusMillis(1)),NOW,AGE).status());
        var reversed=new MindEquityDataSource.Tick(1,"KEY",NOW,NOW.minusMillis(1),NOW,bd("96"),100L);
        assertEquals(INVALID,evaluator.evaluate(p,"KEY",reversed,NOW,AGE).status());
        assertFalse(evaluator.evaluate(p,"KEY",null,NOW,AGE).triggered());
    }

    @Test void staleTradeIsNotMadeFreshByRecentFeedOrReceipt(){
        var p=position("97","105",null);
        var stale=new MindEquityDataSource.Tick(1,"KEY",NOW.minusMillis(2001),NOW,NOW,bd("96"),100L);
        assertEquals(STALE,evaluator.evaluate(p,"KEY",stale,NOW,AGE).status());
        assertEquals(STOP_LOSS,evaluator.evaluate(p,"KEY",tick(1,"KEY","96",NOW.minusSeconds(2)),NOW,AGE).status());
        assertEquals(STALE,evaluator.evaluate(p,"KEY",tick(1,"KEY","96",NOW.minusSeconds(31)),NOW,Duration.ofMinutes(1)).status());
    }

    @Test void missingProtectionAndInvalidConfigurationCannotTrigger(){
        assertEquals(NO_TRIGGER,read(position(null,null,null),"96").status());
        assertEquals(INVALID,read(position("-1","105",null),"96").status());
        assertEquals(INVALID,read(position("97","105","0.1"),"96").status());
        assertEquals(INVALID,evaluator.evaluate(position("97","105",null),"KEY",
                tick(1,"KEY","96",NOW),NOW,Duration.ZERO).status());
    }
}
