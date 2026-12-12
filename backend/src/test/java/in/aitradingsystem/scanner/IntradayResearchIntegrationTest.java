package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;
import static in.aitradingsystem.scanner.IntradayResearchIntegration.Status.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.*;
import in.aitradingsystem.scanner.IntradayResearchIntegration.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class IntradayResearchIntegrationTest {
    private final IntradayResearchIntegration integration=new IntradayResearchIntegration();
    private final SourceStamp priorStamp=new SourceStamp("synthetic prior daily fixture",OPEN.minusSeconds(60));
    private DailyInput priorInput(){return new DailyInput(priorStamp,List.of(PRIOR),List.of(prior()));}

    @Test void exactCatalogueCoverageAndDistinctRoutes(){
        var expected=new TreeSet<String>();
        for(int i=1;i<=83;i++)expected.add("STR-%03d".formatted(i));
        for(int i=213;i<=232;i++)expected.add("STR-%03d".formatted(i));
        var all=integration.catalogue();
        assertEquals(103,all.size());assertEquals(expected,all.stream().map(CatalogueEntry::strategyId).collect(Collectors.toSet()));
        var counts=all.stream().collect(Collectors.groupingBy(CatalogueEntry::route,Collectors.counting()));
        assertEquals(75L,counts.get(Route.CANDLE_ENTRY).longValue());
        assertEquals(7L,counts.get(Route.DAILY_ENTRY).longValue());
        assertEquals(2L,counts.get(Route.UNIVERSE_ENTRY).longValue());
        assertEquals(1L,counts.get(Route.DELIVERY_ENTRY).longValue());
        assertEquals(1L,counts.get(Route.BORROW_ENTRY).longValue());
        assertEquals(4L,counts.get(Route.ANALYTICS).longValue());
        assertEquals(2L,counts.get(Route.POSITION_CONTROL).longValue());
        assertEquals(2L,counts.get(Route.PORTFOLIO_CONTROL).longValue());
        assertEquals(4L,counts.get(Route.EXECUTION_RESEARCH).longValue());
        assertEquals(5L,counts.get(Route.EXISTING_RISK_GATE).longValue());
    }
    @Test void gapDownRoutesPriorSessionToShortObservation(){
        var b=flat(3);for(int i=0;i<3;i++)b.set(i,candle(i,97,98,96,97,1000));
        b.add(candle(3,97,97,94,95,1000));var c=ctx(b);
        var result=integration.dailyEntry("STR-218",c,priorInput());
        assertEquals(OBSERVATIONS,result.status());var s=result.signals().getFirst();
        assertEquals(SHORT,s.direction());assertEquals("STR-218",s.strategyId());
        assertEquals(0,BigDecimal.valueOf(98).compareTo(s.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(89).compareTo(s.hypotheticalTarget()));
        assertEquals(UNSUPPORTED_RULE,integration.dailyEntry("STR-001",c,priorInput()).status());
    }
    @Test void dailyEntryRejectsMissingOrFutureEvidence(){
        var c=ctx(flat(21));
        for(String id:List.of("STR-017","STR-026","STR-033","STR-035","STR-042","STR-043","STR-218")){
            assertEquals(MISSING_OR_FUTURE_INPUT,integration.dailyEntry(id,c,null).status());
            assertEquals(MISSING_OR_FUTURE_INPUT,integration.dailyEntry(id,c,new DailyInput(new SourceStamp("future",OPEN.plusSeconds(1)),List.of(PRIOR),List.of(prior()))).status());
            assertEquals(MISSING_OR_FUTURE_INPUT,integration.dailyEntry(id,c,new DailyInput(priorStamp,List.of(PRIOR.minusDays(1)),List.of(prior()))).status());
        }
    }
    @Test void universeRejectsIncompleteOrDuplicateMembership(){
        var c=ctx(flat(25));var s=new SourceStamp("fixture",c.evaluatedAt());
        for(String id:List.of("STR-014","STR-023")){
            assertEquals(MISSING_OR_FUTURE_INPUT,integration.universeEntry(id,new UniverseInput(s,Set.of(1L,2L),List.of(c))).status());
            assertEquals(INVALID_CONTEXT,integration.universeEntry(id,new UniverseInput(s,Set.of(1L,2L),List.of(c,c))).status());
            assertEquals(MISSING_OR_FUTURE_INPUT,integration.universeEntry(id,new UniverseInput(new SourceStamp("future",c.evaluatedAt().plusSeconds(1)),Set.of(1L),List.of(c))).status());
        }
    }
    @Test void borrowResearchRequiresFreshEvidenceAndPreservesShortDirection(){
        var b=flat(21);b.add(candle(21,100,100,96,97,1500));var c=ctx(b);
        assertEquals(MISSING_OR_FUTURE_INPUT,integration.borrowEntry(c,null,10).status());
        var evidence=new IntradayFinalEntryResearch.BorrowEvidence(1,"RELIANCE-EQ","NSE",
                c.evaluatedAt(),c.evaluatedAt().plusSeconds(30),100,true,"synthetic");
        var r=integration.borrowEntry(c,evidence,10);
        assertEquals(OBSERVATIONS,r.status());assertEquals(SHORT,r.signals().getFirst().direction());
        assertEquals("STR-220",r.signals().getFirst().strategyId());
        assertEquals(NO_OBSERVATION_OR_REJECTED_INPUT,integration.borrowEntry(c,evidence,101).status());
    }
    @Test void deliveryAndRiskInputsCannotBeFabricatedByCandleDispatcher(){
        var c=ctx(flat(21));
        assertEquals(MISSING_OR_FUTURE_INPUT,integration.deliveryEntry(c,null).status());
        assertTrue(integration.gapRisk(c,null,BigDecimal.valueOf(.03)).isEmpty());
        assertTrue(integration.liquidity(c,LONG,null,10,BigDecimal.valueOf(.003),BigDecimal.TEN,null).isEmpty());
        assertTrue(integration.correlation(c,LONG,List.of(),.8,null).isEmpty());
        assertEquals(IntradayDirectionalResearchScanner.Status.UNSUPPORTED_RULE,integration.candleEntry("STR-229",LONG,c).status());
    }
    @Test void typedControlsRemainSeparateFromEntrySignals(){
        var c=ctx(flat(21));
        assertEquals(IntradayFinalRiskResearch.Rule.RANGE_FORECAST,integration.rangeForecast(c).orElseThrow().rule());
        assertEquals(20,integration.volatilitySizing(c,BigDecimal.valueOf(100),BigDecimal.valueOf(2000)).orElseThrow().hypotheticalQuantity());
        assertTrue(integration.timeExit(OPEN,OPEN.plusSeconds(1800),Duration.ofMinutes(30)).orElseThrow().exitDue());
        assertTrue(integration.gapRisk(c,priorInput(),BigDecimal.valueOf(.03)).orElseThrow().withinLimit());
        assertEquals(80,integration.participation(c,BigDecimal.valueOf(.1),20).orElseThrow().remainingQuantity());
        assertEquals(List.of(34L,34L,33L),integration.slice(101,40,3).orElseThrow().hypotheticalSlices());
        assertTrue(integration.unusualVolume(c).isEmpty());
        assertTrue(integration.volatilityRegime(c).isEmpty());
        assertTrue(integration.volatilityTarget(c,.005).isEmpty());
        assertTrue(integration.trailingStop(c,null).isEmpty());
        var q=new IntradayFinalRiskResearch.Quote(1,"RELIANCE-EQ","NSE",c.evaluatedAt(),new BigDecimal("99.9"),new BigDecimal("100.1"),100,100);
        assertTrue(integration.liquidity(c,LONG,q,50,new BigDecimal(".003"),BigDecimal.TEN,new SourceStamp("fixture",c.evaluatedAt())).orElseThrow().withinLimit());
    }
}
