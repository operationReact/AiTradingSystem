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
    @Test void sharedPreparedPrefixPreservesAllRuleAndDirectionResults(){
        var up=flat(20);up.add(candle(20,100,103,100,102,1000));
        var down=flat(21);down.add(candle(21,100,100,96,97,1500));
        for(var c:java.util.List.of(ctx(flat(1)),ctx(flat(74)),ctx(up),ctx(down))){
            var prepared=IntradayDirectionalResearchScanner.prepare(c);
            assertNotNull(prepared);
            assertEquals(c.candles().size(),prepared.size());
            assertEquals(c.candles().getLast().candleTime(),prepared.candleTime());
            for(var definition:scanner.definitions())
                for(var direction:IntradayDirectionalResearchScanner.Direction.values())
                    assertEquals(scanner.evaluate(definition.strategyId(),direction,c),
                        scanner.evaluatePrepared(definition.strategyId(),direction,prepared),
                        definition.strategyId()+" "+direction);
        }
    }
    @Test void sharedGeometryMatchesIndependentRawEvaluationAcrossBothFamiliesAndPrefixes(){
        // Deterministic varied prices, positive volume, and deliberate boundary breaks.
        var random=new java.util.Random(16122026);
        int observations=0;
        for(int fixture=0;fixture<4;fixture++){
            var bars=flat(11);
            int prior=100;
            for(int i=11;i<74;i++){
                int close=Math.max(25,prior+random.nextInt(9)-4);
                bars.add(candle(i,prior,Math.max(prior,close)+1,Math.min(prior,close)-1,close,
                    1000+random.nextInt(4000)));
                prior=close;
            }
            for(int size:new int[]{5,10,11,12,21,40,74}){
                var c=ctx(new java.util.ArrayList<>(bars.subList(0,size)));
                var prepared=IntradayDirectionalResearchScanner.prepare(c);
                assertNotNull(prepared);
                var longBars=prepared.geometry(true);
                var shortBars=prepared.geometry(false);
                assertSame(longBars,prepared.geometry(true));
                assertSame(shortBars,prepared.geometry(false));
                assertNotSame(longBars,shortBars);
                assertThrows(UnsupportedOperationException.class,()->longBars.clear());
                for(int i=0;i<size;i++){
                    var original=c.candles().get(i);
                    var a=longBars.get(i);var b=shortBars.get(i);
                    assertEquals(Double.doubleToRawLongBits(original.open().doubleValue()),Double.doubleToRawLongBits(a.open()));
                    assertEquals(Double.doubleToRawLongBits(-original.low().doubleValue()),Double.doubleToRawLongBits(b.high()));
                    assertEquals(Double.doubleToRawLongBits(-original.high().doubleValue()),Double.doubleToRawLongBits(b.low()));
                    assertEquals(original.volume(),a.volume());
                    assertEquals(original.volume(),b.volume());
                }
                var price=new IntradayPriceActionResearchBatch();
                for(var pattern:IntradayPriceActionResearchBatch.Pattern.values())
                    for(var direction:IntradayPriceActionResearchBatch.Direction.values()){
                        var raw=price.evaluate(pattern,direction,c);
                        assertEquals(raw,price.evaluatePrepared(pattern,direction,prepared),pattern+" "+direction);
                        if(raw.isPresent())observations++;
                    }
                var structure=new IntradayStructureVolumeResearchBatch();
                for(var pattern:IntradayStructureVolumeResearchBatch.Pattern.values())
                    for(var direction:IntradayStructureVolumeResearchBatch.Direction.values()){
                        var raw=structure.evaluate(pattern,direction,c);
                        assertEquals(raw,structure.evaluatePrepared(pattern,direction,prepared),pattern+" "+direction);
                        if(raw.isPresent())observations++;
                    }
                var volume=new IntradayVolumeVolatilityResearchBatch();
                for(var pattern:IntradayVolumeVolatilityResearchBatch.Pattern.values())
                    for(var direction:IntradayVolumeVolatilityResearchBatch.Direction.values()){
                        var raw=volume.evaluate(pattern,direction,c);
                        assertEquals(raw,volume.evaluatePrepared(pattern,direction,prepared),pattern+" "+direction);
                    }
                assertNotSame(longBars,IntradayDirectionalResearchScanner.prepare(c).geometry(true));
            }
        }
        // Ensure parity covers actual observations, not just empty results.
        var rising=flat(11);rising.add(candle(11,100,105,100,104,1500));
        var c=ctx(rising);
        var price=new IntradayPriceActionResearchBatch();
        var raw=price.evaluate(IntradayPriceActionResearchBatch.Pattern.SUPPORT_RESISTANCE_BREAK,
                IntradayPriceActionResearchBatch.Direction.LONG,c);
        assertTrue(raw.isPresent());
        assertEquals(raw,price.evaluatePrepared(IntradayPriceActionResearchBatch.Pattern.SUPPORT_RESISTANCE_BREAK,
                IntradayPriceActionResearchBatch.Direction.LONG,IntradayDirectionalResearchScanner.prepare(c)));
    }
    @Test void preparedPrefixRejectsInvalidAndStaleInputs(){
        var duplicate=flat(21);duplicate.set(1,duplicate.getFirst());
        assertNull(IntradayDirectionalResearchScanner.prepare(ctx(duplicate)));
        assertNull(IntradayDirectionalResearchScanner.prepare(ctx(flat(21),22)));
        assertNull(IntradayDirectionalResearchScanner.prepare(null));
        assertEquals(INVALID_CONTEXT,scanner.evaluatePrepared("STR-001",LONG,null).status());
        assertEquals(UNSUPPORTED_RULE,scanner.evaluatePrepared("STR-999",LONG,null).status());
        assertEquals(UNSUPPORTED_DIRECTION,scanner.evaluatePrepared("STR-001",null,null).status());
    }
    @Test void signalConstructorRejectsWrongSidePriceGeometry(){
        assertThrows(IllegalArgumentException.class,()->new IntradayDirectionalResearchScanner.Signal("STR-001",SHORT,
                1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN,OPEN.plusSeconds(300),
                new BigDecimal("100"),new BigDecimal("99"),new BigDecimal("102"),java.util.List.of()));
    }
}
