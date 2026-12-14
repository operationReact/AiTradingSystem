package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import java.math.BigDecimal;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class IntradayDirectionalResearchScannerTest {
    private final IntradayDirectionalResearchScanner scanner=new IntradayDirectionalResearchScanner();

    @Test void registryContainsExactlyTheCandleOnlyEntryRules(){
        var expected=new TreeSet<String>();
        for(int i=1;i<=81;i++)expected.add("STR-%03d".formatted(i));
        for(int i:new int[]{14,17,23,26,33,35,42,43,71,73,75,79})expected.remove("STR-%03d".formatted(i));
        for(int i:new int[]{213,214,215,216,217,219})expected.add("STR-%03d".formatted(i));
        var actual=new TreeSet<String>();
        for(var d:scanner.definitions()){
            assertTrue(actual.add(d.strategyId()));
            assertTrue(d.minimumCandles()>0&&d.minimumCandles()<75);
            assertFalse(d.directions().isEmpty());
        }
        assertEquals(75,actual.size());
        assertEquals(expected,actual);
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayDirectionalResearchScanner.class));
    }
    @Test void explicitLongSignalPreservesPricesAndProvenance(){
        var b=flat(20);b.add(candle(20,100,103,100,102,1000));
        var c=ctx(b);var result=scanner.evaluate("STR-001",LONG,c);
        assertEquals(OBSERVATION,result.status());var s=result.signal().orElseThrow();
        assertEquals("STR-001",s.strategyId());assertEquals(LONG,s.direction());
        assertEquals(c.instrumentId(),s.instrumentId());assertEquals(c.tradingSymbol(),s.tradingSymbol());
        assertEquals(c.exchange(),s.exchange());assertEquals(c.interval(),s.interval());
        assertEquals(c.evaluatedAt(),s.evaluatedAt());assertEquals(b.getLast().candleTime(),s.candleTime());
        assertEquals(0,new BigDecimal("102").compareTo(s.referencePrice()));
        assertEquals(0,new BigDecimal("99").compareTo(s.invalidationPrice()));
        assertEquals(0,new BigDecimal("108").compareTo(s.hypotheticalTarget()));
        assertEquals(result,scanner.evaluate("STR-001",LONG,c));
    }
    @Test void shortBreakdownCannotBeInterpretedAsLong(){
        var b=flat(21);b.add(candle(21,100,100,96,97,1500));var c=ctx(b);
        var r=scanner.evaluate("STR-214",SHORT,c);assertEquals(OBSERVATION,r.status());
        var s=r.signal().orElseThrow();assertEquals(SHORT,s.direction());
        assertTrue(s.invalidationPrice().compareTo(s.referencePrice())>0);
        assertTrue(s.hypotheticalTarget().compareTo(s.referencePrice())<0);
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluate("STR-214",LONG,c).status());
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluate("STR-002",SHORT,c).status());
    }
    @Test void mirroredPriceActionBreakoutsPreserveDirection(){
        var l=flat(11);l.add(candle(11,100,105,100,104,1500));
        var s=flat(11);s.add(candle(11,100,100,95,96,1500));
        for(var r:java.util.List.of(scanner.evaluate("STR-048",LONG,ctx(l)),scanner.evaluate("STR-048",SHORT,ctx(s)))){
            assertEquals(OBSERVATION,r.status());
            assertTrue(r.signal().orElseThrow().reasons().contains("RESEARCH_ONLY"));
        }
        assertEquals(LONG,scanner.evaluate("STR-048",LONG,ctx(l)).signal().orElseThrow().direction());
        assertEquals(SHORT,scanner.evaluate("STR-048",SHORT,ctx(s)).signal().orElseThrow().direction());
    }
    @Test void allDefinitionsRespectDirectionAndDoNotErrorOnFlatCompletedCandles(){
        var c=ctx(flat(74));
        for(var d:scanner.definitions())for(var direction:IntradayDirectionalResearchScanner.Direction.values()){
            var r=scanner.evaluate(d.strategyId(),direction,c);
            if(!d.directions().contains(direction))assertEquals(UNSUPPORTED_DIRECTION,r.status(),d.strategyId());
            else assertEquals(NO_OBSERVATION,r.status(),d.strategyId()+" "+direction);
        }
    }
    @Test void everySupportedDirectionRespectsWarmupAndPointInTimeInput(){
        for(var d:scanner.definitions())for(var direction:d.directions()){
            String label=d.strategyId()+" "+direction;
            int n=d.minimumCandles();
            if(n>1)assertEquals(NO_OBSERVATION,
                    scanner.evaluate(d.strategyId(),direction,ctx(flat(n-1))).status(),label);
            var b=flat(74);
            assertEquals(INVALID_CONTEXT,scanner.evaluate(d.strategyId(),direction,
                    new ScanContext(1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(74*300L-1),b)).status(),label);
            assertEquals(INVALID_CONTEXT,scanner.evaluate(d.strategyId(),direction,ctx(b,75)).status(),label);
            b.set(1,b.getFirst());
            assertEquals(INVALID_CONTEXT,scanner.evaluate(d.strategyId(),direction,ctx(b)).status(),label);
            b=flat(74);
            b.set(1,normal(1,100,0));
            assertEquals(INVALID_CONTEXT,scanner.evaluate(d.strategyId(),direction,ctx(b)).status(),label);
        }
    }
    @Test void everySupportedDirectionIsDeterministicAcrossDiverseCompletedSessionPrefixes(){
        for(int profile=0;profile<4;profile++){
            var bars=flat(74);
            for(int i=0;i<bars.size();i++){
                double p=switch(profile){
                    case 0 -> 100+i*0.35;
                    case 1 -> 150-i*0.35;
                    case 2 -> 100+4*Math.sin(i*0.7);
                    default -> 100+(i<35?i*0.15:(i-35)%5*2.5);
                };
                bars.set(i,normal(i,p,1000L+(i%7)*200L));
            }
            for(var d:scanner.definitions())for(var direction:d.directions()){
                for(int n=d.minimumCandles();n<=74;n+=5){
                    var c=ctx(bars.subList(0,n));
                    String label=d.strategyId()+" "+direction+" profile="+profile+" bars="+n;
                    var a=scanner.evaluate(d.strategyId(),direction,c);
                    assertTrue(a.status()==OBSERVATION||a.status()==NO_OBSERVATION,label+" "+a.status());
                    assertEquals(a,scanner.evaluate(d.strategyId(),direction,c),label);
                    a.signal().ifPresent(s->{
                        assertEquals(d.strategyId(),s.strategyId(),label);
                        assertEquals(direction,s.direction(),label);
                        assertEquals(c.candles().getLast().candleTime(),s.candleTime(),label);
                        assertEquals(c.evaluatedAt(),s.evaluatedAt(),label);
                    });
                }
            }
        }
    }
    @Test void externalDataAndControlsAreNotSilentlyDispatched(){
        var c=ctx(flat(74));
        for(int i:new int[]{14,17,23,26,33,35,42,43,71,73,75,79,82,83,218,220,221,222,223,224,225,226,227,228,229,230,231,232})
            assertEquals(UNSUPPORTED_RULE,scanner.evaluate("STR-%03d".formatted(i),LONG,c).status());
        assertEquals(UNSUPPORTED_RULE,scanner.evaluate("STR-999",LONG,c).status());
    }
    @Test void malformedDataIsDistinguishedFromInsufficientWarmup(){
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-001",LONG,ctx(flat(20))).status());
        assertEquals(INVALID_CONTEXT,scanner.evaluate("STR-001",LONG,null).status());
        assertEquals(INVALID_CONTEXT,scanner.evaluate("STR-001",LONG,ctx(flat(21),22)).status());
        var b=flat(21);b.set(1,b.getFirst());
        assertEquals(INVALID_CONTEXT,scanner.evaluate("STR-001",LONG,ctx(b)).status());
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluate("STR-001",null,ctx(flat(21))).status());
    }
    @Test void exactExistingMappingsAreLongOnlyAndReplayable(){
        var b=flat(3);b.add(candle(3,100,104,100,103,1500));
        assertEquals(OBSERVATION,scanner.evaluate("STR-024",LONG,ctx(b)).status());
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluate("STR-024",SHORT,ctx(b)).status());
        assertEquals(NO_OBSERVATION,scanner.evaluate("STR-036",LONG,ctx(flat(16))).status());
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluate("STR-036",SHORT,ctx(flat(16))).status());
    }
    @Test void signalConstructorRejectsWrongSidePriceGeometry(){
        assertThrows(IllegalArgumentException.class,()->new IntradayDirectionalResearchScanner.Signal("STR-001",SHORT,
                1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN,OPEN.plusSeconds(300),
                new BigDecimal("100"),new BigDecimal("99"),new BigDecimal("102"),java.util.List.of()));
    }
}
