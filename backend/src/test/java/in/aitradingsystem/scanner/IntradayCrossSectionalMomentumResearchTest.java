package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IntradayCrossSectionalMomentumResearchTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private static final Set<Long> UNIVERSE = Set.of(1L,2L,3L,4L);
    private final IntradayCrossSectionalMomentumResearch strategy = new IntradayCrossSectionalMomentumResearch();

    @Test void strongestAcrossBothWindowsProducesDeterministicCandidate() {
        var contexts = universe();
        var results = strategy.evaluate(UNIVERSE,contexts);
        assertEquals(results,strategy.evaluate(UNIVERSE,contexts));
        assertEquals(1,results.size());
        var leader=results.getFirst();
        assertEquals(1L,leader.instrumentId());
        assertEquals(IntradayCrossSectionalMomentumResearch.NAME,leader.strategy());
        assertEquals(0,BigDecimal.valueOf(120).compareTo(leader.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(99).compareTo(leader.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(162).compareTo(leader.suggestedTarget()));
        assertTrue(leader.reasons().containsAll(List.of("TOP_QUARTILE_6_AND_24_BAR_RETURNS",
                "BOTH_RETURNS_AT_LEAST_0_5_PERCENT","SYNCHRONIZED_FIXED_UNIVERSE","RESEARCH_CANDIDATE_ONLY")));
    }

    @Test void inconsistentShortAndLongLeadersAbstain() {
        var contexts=universe();
        contexts.set(0,series(1,100,119,120));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
    }

    @Test void percentageReturnNotNominalPriceDeterminesRanking() {
        var contexts=universe();
        contexts.set(1,series(2,1000,1000,1100));
        assertEquals(1L,strategy.evaluate(UNIVERSE,contexts).getFirst().instrumentId());
    }

    @Test void boundaryTiesDoNotSelectArbitrarily() {
        var contexts=universe();
        contexts.set(1,series(2,100,100,120));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
    }

    @Test void belowMinimumReturnInEitherWindowAbstains() {
        var contexts=new ArrayList<>(List.of(series(1,100,120,120),series(2,100,100,99),
                series(3,100,100,98),series(4,100,100,97)));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        contexts.set(0,series(1,120,100,120));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
    }

    @Test void inputOrderDoesNotAffectRanking() {
        var contexts=universe();
        var expected=strategy.evaluate(UNIVERSE,contexts);
        Collections.reverse(contexts);
        assertEquals(expected,strategy.evaluate(UNIVERSE,contexts));
    }

    @Test void missingUnknownAndDuplicateUniverseMembersAbstain() {
        var contexts=universe();
        contexts.removeLast();
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        contexts.add(contexts.getFirst());
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        assertTrue(strategy.evaluate(Set.of(1L,2L,3L,5L),universe()).isEmpty());
    }

    @Test void inconsistentCutoffsOrEvaluationInstantsAbstain() {
        var contexts=universe();
        var c=contexts.getFirst();
        contexts.set(0,new ScanContext(c.instrumentId(),c.tradingSymbol(),c.exchange(),c.interval(),
                c.evaluatedAt().plusSeconds(1),c.candles()));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        var bars=new ArrayList<>(c.candles());
        bars.add(candle(1,25,121,1000));
        contexts.set(0,context(1,bars,26));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
    }

    @Test void incompleteStaleAndInsufficientHistoryAbstain() {
        for(long offset:new long[]{-1,300}) {
            var contexts=universe();
            var c=contexts.getFirst();
            contexts.set(0,new ScanContext(c.instrumentId(),c.tradingSymbol(),c.exchange(),c.interval(),
                    c.evaluatedAt().plusSeconds(offset),c.candles()));
            assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        }
        var contexts=universe();
        contexts.set(0,context(1,contexts.getFirst().candles().subList(0,24),24));
        assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
    }

    @Test void gapsDuplicatesWrongInstrumentAndZeroVolumeInvalidateUniverse() {
        for(int mode=0;mode<4;mode++) {
            var contexts=universe();
            var bars=new ArrayList<>(contexts.getFirst().candles());
            switch(mode) {
                case 0 -> bars.set(5,bars.get(4));
                case 1 -> bars.remove(5);
                case 2 -> bars.set(5,candle(99,5,100,1000));
                case 3 -> bars.set(5,candle(1,5,100,0));
                default -> throw new AssertionError();
            }
            contexts.set(0,context(1,bars,25));
            assertTrue(strategy.evaluate(UNIVERSE,contexts).isEmpty());
        }
    }

    private static ArrayList<ScanContext> universe() {
        return new ArrayList<>(List.of(series(1,100,100,120),series(2,100,100,110),
                series(3,100,100,105),series(4,100,100,99)));
    }

    private static ScanContext series(long id,long base,long shortBase,long latest) {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<24;i++) bars.add(candle(id,i,i==18?shortBase:base,1000));
        bars.add(candle(id,24,latest,1000));
        return context(id,bars,25);
    }

    private static ScanContext context(long id,List<MarketCandle> bars,int elapsed) {
        return new ScanContext(id,"STOCK"+id,"NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle candle(long id,int i,long price,long volume) {
        var p=BigDecimal.valueOf(price);
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(id*100+i,id,"NSE","STOCK"+id,Long.toString(id),null,
                "FIVE_MINUTE",t,p,p.add(BigDecimal.ONE),p.subtract(BigDecimal.ONE),p,volume,
                "TEST_FIXTURE",t.plusSeconds(300));
    }
}
