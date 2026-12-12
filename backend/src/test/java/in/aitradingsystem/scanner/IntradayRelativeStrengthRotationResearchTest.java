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

class IntradayRelativeStrengthRotationResearchTest {
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private static final Set<Long> UNIVERSE = Set.of(1L, 2L, 3L, 4L);
    private final IntradayRelativeStrengthRotationResearch strategy = new IntradayRelativeStrengthRotationResearch();

    @Test void freshTopQuartileEntryProducesOnlyNewLeader() {
        var results = strategy.evaluate(UNIVERSE, universe());
        assertEquals(1, results.size());
        var leader = results.getFirst();
        assertEquals(2L, leader.instrumentId());
        assertEquals(IntradayRelativeStrengthRotationResearch.NAME, leader.strategy());
        assertEquals(0, BigDecimal.valueOf(120).compareTo(leader.referencePrice()));
        assertEquals(0, BigDecimal.valueOf(99).compareTo(leader.suggestedStop()));
        assertEquals(0, BigDecimal.valueOf(162).compareTo(leader.suggestedTarget()));
        assertTrue(leader.reasons().contains("FRESH_TOP_QUARTILE_ENTRY"));
    }

    @Test void permutationDoesNotChangeResults() {
        var contexts = universe();
        var expected = strategy.evaluate(UNIVERSE, contexts);
        Collections.reverse(contexts);
        assertEquals(expected, strategy.evaluate(UNIVERSE, contexts));
    }

    @Test void percentageReturnNotAbsolutePriceDeterminesRank() {
        var contexts = universe();
        contexts.set(0, series(1, 1000, 1100, 1110));
        assertEquals(2L, strategy.evaluate(UNIVERSE, contexts).getFirst().instrumentId());
    }

    @Test void cutoffTieAbstainsRatherThanArbitraryRanking() {
        var contexts = universe();
        contexts.set(0, series(1, 100, 110, 120));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
    }

    @Test void unchangedLeaderDoesNotRepeatSignal() {
        var contexts = universe();
        contexts.set(0, series(1, 100, 130, 140));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
    }

    @Test void negativeReturnsDoNotQualifyEvenWhenRankImproves() {
        var contexts = new ArrayList<>(List.of(series(1,100,95,90), series(2,100,90,97),
                series(3,100,89,88), series(4,100,88,87)));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
    }

    @Test void missingMemberOrDuplicateFailsWholeUniverse() {
        var contexts = universe();
        contexts.removeLast();
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
        contexts.add(contexts.getFirst());
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
        assertTrue(strategy.evaluate(Set.of(1L,2L,3L,5L), universe()).isEmpty());
    }

    @Test void mismatchedCutoffOrEvaluationInstantFailsWholeUniverse() {
        var contexts = universe();
        var c = contexts.getFirst();
        contexts.set(0, new ScanContext(c.instrumentId(), c.tradingSymbol(), c.exchange(), c.interval(),
                c.evaluatedAt().plusSeconds(1), c.candles()));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
        contexts = universe();
        c = contexts.getFirst();
        var extra = new ArrayList<>(c.candles());
        extra.add(candle(1,14,112,1000));
        contexts.set(0, context(1,extra,15));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
    }

    @Test void staleIncompleteAndInsufficientBarsFailWholeUniverse() {
        for (long offset : new long[]{-1,300}) {
            var contexts = universe();
            var c = contexts.getFirst();
            contexts.set(0, new ScanContext(c.instrumentId(),c.tradingSymbol(),c.exchange(),c.interval(),
                    c.evaluatedAt().plusSeconds(offset),c.candles()));
            assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
        }
        var contexts = universe();
        contexts.set(0,context(1,contexts.getFirst().candles().subList(0,13),13));
        assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
    }

    @Test void duplicateGapZeroVolumeOrWrongInstrumentFailsWholeUniverse() {
        for (int mode = 0; mode < 4; mode++) {
            var contexts = universe();
            var bars = new ArrayList<>(contexts.getFirst().candles());
            switch (mode) {
                case 0 -> bars.set(5,bars.get(4));
                case 1 -> bars.remove(5);
                case 2 -> bars.set(5,candle(1,5,100,0));
                case 3 -> bars.set(5,candle(99,5,100,1000));
                default -> throw new AssertionError();
            }
            contexts.set(0,context(1,bars,14));
            assertTrue(strategy.evaluate(UNIVERSE, contexts).isEmpty());
        }
    }

    private static ArrayList<ScanContext> universe() {
        return new ArrayList<>(List.of(series(1,100,110,111), series(2,100,105,120),
                series(3,100,102,103), series(4,100,99,98)));
    }

    private static ScanContext series(long id,long base,long previous,long latest) {
        var bars = new ArrayList<MarketCandle>();
        for (int i=0;i<12;i++) bars.add(candle(id,i,base,1000));
        bars.add(candle(id,12,previous,1000));
        bars.add(candle(id,13,latest,1000));
        return context(id,bars,14);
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
