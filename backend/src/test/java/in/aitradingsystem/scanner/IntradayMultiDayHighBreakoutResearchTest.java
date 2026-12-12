package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;

import in.aitradingsystem.marketdata.MarketCandle;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayMultiDayHighBreakoutResearchTest {
    private static final LocalDate DAY = LocalDate.parse("2026-10-28");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Instant OPEN = Instant.parse("2026-10-28T03:45:00Z");
    private final IntradayMultiDayHighBreakoutResearch strategy = new IntradayMultiDayHighBreakoutResearch();

    @Test void firstFiveSessionHighBreakoutProducesDeterministicCandidate() {
        var ctx = context(signal(103,1000),11);
        var dates = dates();
        var daily = history(dates);
        var candidate = strategy.evaluate(ctx,dates,daily).orElseThrow();
        assertEquals(candidate,strategy.evaluate(ctx,dates,daily).orElseThrow());
        assertEquals(IntradayMultiDayHighBreakoutResearch.NAME,candidate.strategy());
        assertEquals(0,BigDecimal.valueOf(103).compareTo(candidate.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(96).compareTo(candidate.suggestedStop()));
        assertEquals(0,BigDecimal.valueOf(117).compareTo(candidate.suggestedTarget()));
        assertTrue(candidate.reasons().containsAll(List.of("PRIOR_FIVE_COMPLETED_DAILY_SESSIONS", "FIRST_SESSION_CLOSE_ABOVE_PRIOR_5_DAY_HIGH")));
    }

    @Test void olderHighRemainsPartOfReference() {
        var dates = dates();
        var daily = history(dates);
        daily.set(0,daily(dates.getFirst(),110));
        assertTrue(strategy.evaluate(context(signal(103,1000),11),dates,daily).isEmpty());
    }

    @Test void belowThresholdOrLowVolumeAbstains() {
        var dates = dates();
        assertTrue(strategy.evaluate(context(signal(97,1000),11),dates,history(dates)).isEmpty());
        assertTrue(strategy.evaluate(context(signal(103,999),11),dates,history(dates)).isEmpty());
    }

    @Test void sustainedBreakoutDoesNotRepeatSignal() {
        var dates = dates();
        var bars = signal(103,1000);
        bars.add(intraday(11,104,1000));
        assertTrue(strategy.evaluate(context(bars,12),dates,history(dates)).isEmpty());
    }

    @Test void missingDailySessionOrDuplicateIsRejected() {
        var dates = dates();
        var daily = history(dates);
        daily.remove(2);
        var ctx = context(signal(103,1000),11);
        assertTrue(strategy.evaluate(ctx,dates,daily).isEmpty());
        daily.add(2,daily.get(1));
        assertTrue(strategy.evaluate(ctx,dates,daily).isEmpty());
    }

    @Test void currentDayOrFutureDailyBarIsRejected() {
        var dates = dates();
        var daily = history(dates);
        dates.set(dates.size()-1,DAY);
        daily.set(daily.size()-1,daily(DAY,100));
        var ctx = context(signal(103,1000),11);
        assertTrue(strategy.evaluate(ctx,dates,daily).isEmpty());
        dates.set(dates.size()-1,DAY.plusDays(1));
        daily.set(daily.size()-1,daily(DAY.plusDays(1),100));
        assertTrue(strategy.evaluate(ctx,dates,daily).isEmpty());
    }

    @Test void truncatedCalendarAndWrongDailyInstrumentAbstain() {
        var dates = dates();
        var truncated = dates.subList(1,dates.size());
        var ctx = context(signal(103,1000),11);
        assertTrue(strategy.evaluate(ctx,truncated,history(truncated)).isEmpty());
        var daily = history(dates);
        var b = daily.getFirst();
        daily.set(0,new MarketCandle(b.id(),2L,b.exchange(),b.tradingSymbol(),b.symbolToken(),
                b.catalogueVersion(),b.interval(),b.candleTime(),b.open(),b.high(),b.low(),b.close(),
                b.volume(),b.source(),b.fetchedAt()));
        assertTrue(strategy.evaluate(ctx,dates,daily).isEmpty());
    }

    @Test void staleIncompleteAndMissingIntradayBarsAbstain() {
        var dates = dates();
        var daily = history(dates);
        var bars = signal(103,1000);
        assertTrue(strategy.evaluate(context(bars,12),dates,daily).isEmpty());
        var early = new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",
                OPEN.plusSeconds(11*300L-1),bars);
        assertTrue(strategy.evaluate(early,dates,daily).isEmpty());
        bars.add(intraday(11,99,1000));
        bars.remove(5);
        assertTrue(strategy.evaluate(context(bars,12),dates,daily).isEmpty());
    }

    @Test void noDailyHistoryAndInsufficientWarmupAbstain() {
        var dates = dates();
        var bars = signal(103,1000);
        assertTrue(strategy.evaluate(context(bars,11),List.of(),List.of()).isEmpty());
        assertTrue(strategy.evaluate(context(bars.subList(0,10),10),dates,history(dates)).isEmpty());
    }

    @Test void nearHighEqualHighAndWickOnlyBreakoutAbstain() {
        var dates = dates();
        var daily = history(dates);
        for (long price : new long[]{99,100}) {
            assertTrue(strategy.evaluate(context(signal(price,1000),11),dates,daily).isEmpty());
        }
    }

    @Test void priorBreakoutThenRetestCannotRepeatSessionSignal() {
        var dates = dates();
        var bars = signal(103,1000);
        bars.set(5,intraday(5,102,1000));
        assertTrue(strategy.evaluate(context(bars,11),dates,history(dates)).isEmpty());
    }

    @Test void staleDailyWindowAndNonBullishBreakoutAbstain() {
        var dates=dates();
        var stale=dates.stream().map(d->d.minusDays(14)).toList();
        var ctx=context(signal(103,1000),11);
        assertTrue(strategy.evaluate(ctx,stale,history(stale)).isEmpty());
        var bars=signal(103,1000);
        var b=bars.getLast();
        bars.set(10,new MarketCandle(b.id(),b.instrumentId(),b.exchange(),b.tradingSymbol(),b.symbolToken(),
                b.catalogueVersion(),b.interval(),b.candleTime(),b.close(),b.high(),b.low(),b.close(),
                b.volume(),b.source(),b.fetchedAt()));
        assertTrue(strategy.evaluate(context(bars,11),dates,history(dates)).isEmpty());
    }

    // Synthetic weekday calendar for unit testing only, not an official NSE calendar.
    private static ArrayList<LocalDate> dates() {
        var days = new ArrayList<LocalDate>();
        for (var d=DAY.minusDays(1);days.size()<5;d=d.minusDays(1))
            if(d.getDayOfWeek()!=DayOfWeek.SATURDAY && d.getDayOfWeek()!=DayOfWeek.SUNDAY) days.addFirst(d);
        return days;
    }

    private static ArrayList<MarketCandle> history(List<LocalDate> dates) {
        var result = new ArrayList<MarketCandle>();
        for(var d:dates) result.add(daily(d,100));
        return result;
    }

    private static MarketCandle daily(LocalDate date,long high) {
        var t=date.atStartOfDay(IST).toInstant();
        var h=BigDecimal.valueOf(high);
        var p=h.subtract(BigDecimal.ONE);
        return new MarketCandle(date.toEpochDay(),1L,"NSE","RELIANCE-EQ","2885",null,
                "ONE_DAY",t,p,h,p.subtract(BigDecimal.ONE),p,1000,"TEST_FIXTURE",t.plusSeconds(86400));
    }

    private static ArrayList<MarketCandle> signal(long latest,long volume) {
        var bars=new ArrayList<MarketCandle>();
        for(int i=0;i<10;i++) bars.add(intraday(i,97,1000));
        bars.add(intraday(10,latest,volume));
        return bars;
    }

    private static ScanContext context(List<MarketCandle> bars,int elapsed) {
        return new ScanContext(1L,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(elapsed*300L),bars);
    }

    private static MarketCandle intraday(int i,long price,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        var p=BigDecimal.valueOf(price);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,
                "FIVE_MINUTE",t,p.subtract(BigDecimal.ONE),p.add(BigDecimal.ONE),p.subtract(BigDecimal.ONE),p,volume,
                "TEST_FIXTURE",t.plusSeconds(300));
    }
}
