package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction.*;
import static in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Status.*;
import static in.aitradingsystem.scanner.IntradayFinalEntryResearchTest.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * End-to-end reference-output audit of the exact candle-only research registry.
 * Reuses strategy-owned, hand-authored positive fixtures and independently fixed
 * expected entry/stop/target values; no expected values are computed by the scanner.
 * Does not establish profitability, prove every internal indicator formula, or
 * certify a strategy for live execution.
 */
class IntradayAllStrategyReferenceAuditTest {
    record Key(String id, IntradayDirectionalResearchScanner.Direction direction) {}
    record Case(String id,IntradayDirectionalResearchScanner.Direction direction,ScanContext context,
            BigDecimal entry,BigDecimal stop,BigDecimal target) {
        static Case of(String id,IntradayDirectionalResearchScanner.Direction direction,ScanContext context,
                double entry,double stop,double target) {
            return new Case(id,direction,context,BigDecimal.valueOf(entry),BigDecimal.valueOf(stop),BigDecimal.valueOf(target));
        }
        Key key(){return new Key(id,direction);}
    }

    private static List<Case> referenceCases() {
        var cases=new ArrayList<Case>(List.of(
                new EmaCrossResearchStrategyTest().auditCase(),
                new IntradaySupertrendResearchStrategyTest().auditCase(),
                new IntradayAdxResearchStrategyTest().auditCase(),
                new IntradayMacdResearchStrategyTest().auditCase(),
                new IntradayIchimokuResearchStrategyTest().auditCase(),
                new IntradayParabolicSarResearchStrategyTest().auditCase(),
                new IntradayDonchianResearchStrategyTest().auditCase(),
                new IntradayMultiTimeframeResearchStrategyTest().auditCase(),
                new IntradayEmaPullbackResearchStrategyTest().auditCase(),
                new IntradayAnchoredVwapResearchStrategyTest().auditCase(),
                new IntradayMarketStructureResearchStrategyTest().auditCase(),
                new IntradayRsiMomentumResearchStrategyTest().auditCase(),
                new IntradayRocAccelerationResearchStrategyTest().auditCase(),
                new IntradayMacdSignalResearchStrategyTest().auditCase(),
                new IntradayStochasticMomentumResearchStrategyTest().auditCase(),
                new IntradayMomentumDivergenceResearchStrategyTest().auditCase(),
                new IntradayMomentumIgnitionResearchStrategyTest().auditCase(),
                new IntradayTrendContinuationResearchStrategyTest().auditCase(),
                new IntradayTsiMomentumResearchStrategyTest().auditCase(),
                new IntradayDonchianBreakoutResearchStrategyTest().auditCase(),
                new IntradayVolatilityBreakoutResearchStrategyTest().auditCase(),
                new IntradayConsolidationBreakoutResearchStrategyTest().auditCase(),
                new IntradayDarvasBoxResearchStrategyTest().auditCase(),
                new IntradayFlagBreakoutResearchStrategyTest().auditCase(),
                new IntradayTriangleBreakoutResearchStrategyTest().auditCase(),
                new IntradayCupHandleResearchStrategyTest().auditCase(),
                new IntradayRangeExpansionBreakoutResearchStrategyTest().auditCase(),
                new IntradayBollingerReversionResearchStrategyTest().auditCase(),
                new IntradayVwapReclaimResearchStrategyTest().auditCase(),
                new IntradayZScoreReversionResearchStrategyTest().auditCase(),
                new IntradayKeltnerReversionResearchStrategyTest().auditCase(),
                new IntradayShortTermOversoldResearchStrategyTest().auditCase(),
                new IntradayDistanceMaReversionResearchStrategyTest().auditCase(),
                new IntradayPanicReversionResearchStrategyTest().auditCase(),
                new IntradayRsiOverboughtFadeResearchTest().auditCase()));
        var opening=flat(3);opening.add(candle(3,100,104,100,103,1500));
        cases.add(Case.of("STR-024",LONG,ctx(opening),103,101,107));
        // Previous simple RSI14=0; latest RSI14=100*6/(13+6)>30.
        var reversal=flat(15);
        for(int i=0;i<15;i++)reversal.set(i,normal(i,100-i,1000));
        reversal.add(normal(15,92,1000));
        cases.add(Case.of("STR-036",LONG,ctx(reversal),92,85,106));
        cases.addAll(new IntradayPriceActionResearchBatchTest().auditCases());
        cases.addAll(new IntradayStructureVolumeResearchBatchTest().auditCases());
        cases.addAll(new IntradayVolumeVolatilityResearchBatchTest().auditCases());
        cases.addAll(new IntradayFinalEntryResearchTest().auditCases());
        return List.copyOf(cases);
    }

    @TestFactory Stream<DynamicTest> everyRegisteredStrategyAndDirectionMatchesReferenceOutputs() {
        var scanner=new IntradayDirectionalResearchScanner();
        var definitions=scanner.definitions();
        var expected=new HashSet<Key>();
        var ids=new HashSet<String>();
        for(var d:definitions){
            assertTrue(ids.add(d.strategyId()),"duplicate definition "+d.strategyId());
            for(var direction:d.directions())assertTrue(expected.add(new Key(d.strategyId(),direction)));
        }
        assertEquals(75,ids.size(),"explicit research denominator");
        assertEquals(100,expected.size(),"registered strategy-direction denominator");
        var cases=referenceCases();
        Set<Key> actual=new HashSet<>();
        for(var c:cases)assertTrue(actual.add(c.key()),"duplicate reference "+c.key());
        assertEquals(expected,actual,"no registered strategy or direction may lack a reference fixture");
        return cases.stream().map(c->DynamicTest.dynamicTest(c.id()+" "+c.direction(),()->{
            var reading=scanner.evaluate(c.id(),c.direction(),c.context());
            assertEquals(OBSERVATION,reading.status(),c.key().toString());
            var signal=reading.signal().orElseThrow();
            assertEquals(c.id(),signal.strategyId());
            assertEquals(c.direction(),signal.direction());
            assertEquals(c.context().instrumentId(),signal.instrumentId());
            assertEquals(c.context().tradingSymbol(),signal.tradingSymbol());
            assertEquals(c.context().exchange(),signal.exchange());
            assertEquals(c.context().interval(),signal.interval());
            assertEquals(c.context().candles().getLast().candleTime(),signal.candleTime());
            assertEquals(c.context().evaluatedAt(),signal.evaluatedAt());
            assertEquals(0,c.entry().compareTo(signal.referencePrice()),"entry");
            assertEquals(0,c.stop().compareTo(signal.invalidationPrice()),"stop");
            assertEquals(0,c.target().compareTo(signal.hypotheticalTarget()),"target");
            assertEquals(reading,scanner.evaluate(c.id(),c.direction(),c.context()),"repeatability");
        }));
    }
}
