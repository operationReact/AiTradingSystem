package in.aitradingsystem.scanner;

import static org.junit.jupiter.api.Assertions.*;
import static in.aitradingsystem.scanner.IntradayVolumeVolatilityResearchBatch.Pattern.*;
import static in.aitradingsystem.scanner.IntradayVolumeVolatilityResearchBatch.Direction.*;
import static in.aitradingsystem.scanner.IntradayVolumeVolatilityResearchBatch.StopStatus.*;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayVolumeVolatilityResearchBatch.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayVolumeVolatilityResearchBatchTest {
    private static final Instant OPEN=Instant.parse("2026-10-28T03:45:00Z");
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    private final IntradayVolumeVolatilityResearchBatch evaluator=new IntradayVolumeVolatilityResearchBatch();

    @Test void moneyFlowRecovery() { positive(MONEY_FLOW_INDEX,LONG,88,85,94); }
    @Test void volumeProfileProxyReversion() { positive(VOLUME_PROFILE_REVERSION,LONG,98.5,98,100.25); }
    @Test void vwapBandBreakout() { positive(VWAP_BAND_BREAKOUT,LONG,104,100,112); }
    @Test void pivotAnchoredVwapReclaim() { positive(ANCHORED_VWAP_RECLAIM,LONG,102,99,108); }
    @Test void liquiditySweepRecovery() { positive(LIQUIDITY_SWEEP,LONG,102,97,112); }
    @Test void atrBreakout() { positive(ATR_BREAKOUT,LONG,102,100,106); }
    @Test void bollingerSqueezeRelease() { positive(BOLLINGER_SQUEEZE,LONG,103,100,109); }
    @Test void keltnerSqueezeRelease() { positive(KELTNER_SQUEEZE,LONG,115,100,145); }
    @Test void volatilityContractionBreakout() { positive(VOLATILITY_CONTRACTION,LONG,106,99,120); }
    @Test void volatilityExpansion() { positive(VOLATILITY_EXPANSION,LONG,119,100,157); }
    @Test void rangeCompressionBreakout() { positive(RANGE_COMPRESSION,LONG,106,99,120); }

    @Test void symmetricShortSignals() {
        for(var p:List.of(MONEY_FLOW_INDEX,VWAP_BAND_BREAKOUT,ANCHORED_VWAP_RECLAIM,LIQUIDITY_SWEEP,
                ATR_BREAKOUT,BOLLINGER_SQUEEZE,KELTNER_SQUEEZE,VOLATILITY_CONTRACTION,VOLATILITY_EXPANSION,RANGE_COMPRESSION)) {
            var b=fixture(p); var o=evaluator.evaluate(p,SHORT,ctx(reflect(b),b.size())).orElseThrow();
            assertEquals(SHORT,o.direction());
            assertTrue(o.invalidationPrice().compareTo(o.referencePrice())>0);
            assertTrue(o.hypotheticalTarget().compareTo(o.referencePrice())<0);
        }
    }
    @Test void mfiRequiresFreshExtremeRecovery() {
        var b=fixture(MONEY_FLOW_INDEX);b.set(15,candle(15,86,89,86,88,1000)); absent(MONEY_FLOW_INDEX,b);
    }
    @Test void profileRequiresPriceDiscountAndRewardToProxyPoc() {
        var b=fixture(VOLUME_PROFILE_REVERSION);b.set(20,candle(20,97,100,95,99.5,1000));absent(VOLUME_PROFILE_REVERSION,b);
        assertTrue(evaluator.evaluate(VOLUME_PROFILE_REVERSION,SHORT,ctx(reflect(fixture(VOLUME_PROFILE_REVERSION)),21)).isEmpty());
    }
    @Test void vwapRequiresPriorVarianceAndVolume() {
        var b=fixture(VWAP_BAND_BREAKOUT);b.set(20,candle(20,100,105,100,104,1249));absent(VWAP_BAND_BREAKOUT,b);
        for(int i=0;i<20;i++) b.set(i,normal(i,100,1000));
        b.set(20,candle(20,100,105,100,104,2000));absent(VWAP_BAND_BREAKOUT,b);
    }
    @Test void vwapRejectsAlreadyOutsidePriorBand() {
        var b=fixture(VWAP_BAND_BREAKOUT);
        // Typical-price standard deviation is only 0.0333; last close 100.1 is already above the prior band.
        for(int i=0;i<20;i++)b.set(i,candle(i,100,100.6,99.4,i%2==0?99.9:100.1,1000));
        absent(VWAP_BAND_BREAKOUT,b);
    }
    @Test void anchoredVwapRequiresConfirmedPivotAndUnbrokenAnchor() {
        var b=fixture(ANCHORED_VWAP_RECLAIM);b.set(5,candle(5,105,110,99,105,1000));absent(ANCHORED_VWAP_RECLAIM,b);
        b=fixture(ANCHORED_VWAP_RECLAIM);b.set(11,candle(11,100,103,94,102,1000));absent(ANCHORED_VWAP_RECLAIM,b);
    }
    @Test void unusualVolumeUsesPriorWindowAndRequiresNonzeroVariance() {
        var b=fixture(UNUSUAL_VOLUME);var a=evaluator.unusualVolume(ctx(b,21)).orElseThrow();
        assertEquals(UNUSUAL_VOLUME,a.pattern());assertEquals(3000.0/1100,a.ratio(),1e-9);assertEquals(19,a.zScore(),1e-9);
        b.set(20,normal(20,100,2000));assertTrue(evaluator.unusualVolume(ctx(b,21)).isEmpty());
        for(int i=0;i<20;i++)b.set(i,normal(i,100,1000));
        b.set(20,normal(20,100,3000));assertTrue(evaluator.unusualVolume(ctx(b,21)).isEmpty());
    }
    @Test void sweepRequiresReclaimAndConfirmation() {
        var b=fixture(LIQUIDITY_SWEEP);b.set(10,candle(10,100,101,97,98,1000));absent(LIQUIDITY_SWEEP,b);
        b=fixture(LIQUIDITY_SWEEP);b.set(11,candle(11,100,103,100,101,1000));absent(LIQUIDITY_SWEEP,b);
    }
    @Test void actualDeliveryDataRequiredAndPriorHighBreakout() {
        var b=fixture(DELIVERY_VOLUME_BREAKOUT);var dates=dates();var h=delivery(dates);
        var o=evaluator.deliveryBreakout(ctx(b,11),dates,h).orElseThrow();
        assertEquals(DELIVERY_VOLUME_BREAKOUT,o.pattern());assertEquals(LONG,o.direction());
        assertEquals(0,new BigDecimal("106").compareTo(o.referencePrice()));
        assertEquals(0,new BigDecimal("99").compareTo(o.invalidationPrice()));
        assertEquals(0,new BigDecimal("120").compareTo(o.hypotheticalTarget()));
        assertTrue(evaluator.deliveryBreakout(ctx(b,11),null,null).isEmpty());
        assertTrue(evaluator.evaluate(DELIVERY_VOLUME_BREAKOUT,LONG,ctx(b,11)).isEmpty());
    }
    @Test void deliveryRejectsUnpublishedOrInsufficientQuantitiesAndCalendarMismatch() {
        var b=fixture(DELIVERY_VOLUME_BREAKOUT);var dates=dates();var h=delivery(dates);
        var last=h.getLast();
        h.set(4,new DeliveryDay(last.session(),1,"RELIANCE-EQ","NSE",last.high(),3000,2000,OPEN.plusSeconds(1)));
        assertTrue(evaluator.deliveryBreakout(ctx(b,11),dates,h).isEmpty());
        h=delivery(dates);h.set(4,new DeliveryDay(last.session(),1,"RELIANCE-EQ","NSE",last.high(),3000,1000,last.publishedAt()));
        assertTrue(evaluator.deliveryBreakout(ctx(b,11),dates,h).isEmpty());
        h=delivery(dates);h.removeLast();assertTrue(evaluator.deliveryBreakout(ctx(b,11),dates,h).isEmpty());
        h=delivery(dates);b.set(3,candle(3,100,107,99,106,1000));
        assertTrue(evaluator.deliveryBreakout(ctx(b,11),dates,h).isEmpty());
    }
    @Test void atrBreakoutRequiresBufferBeyondResistance() {
        var b=fixture(ATR_BREAKOUT);b.set(21,candle(21,100,103,100,101.5,1000));absent(ATR_BREAKOUT,b);
    }
    @Test void atrTrailingStopTightensOnlyAfterBarClose() {
        var b=fixture(ATR_TRAILING_STOP);
        var s=state(LONG,95,15);
        var u=evaluator.trailingStop(ctx(b,16),s).orElseThrow();
        assertEquals(TIGHTEN,u.status());assertEquals(0,new BigDecimal("97.57").compareTo(u.stop()));
        assertEquals(OPEN.plusSeconds(16*300L),u.effectiveAfter());
        var shortUpdate=evaluator.trailingStop(ctx(reflect(b),16),state(SHORT,105,15)).orElseThrow();
        assertEquals(TIGHTEN,shortUpdate.status());assertEquals(0,new BigDecimal("102.43").compareTo(shortUpdate.stop()));
        assertTrue(evaluator.evaluate(ATR_TRAILING_STOP,LONG,ctx(b,16)).isEmpty());
    }
    @Test void atrTrailingStopNeverLoosensOrRetroactivelyMovesTouchedStop() {
        var b=fixture(ATR_TRAILING_STOP);
        var hold=evaluator.trailingStop(ctx(b,16),state(LONG,99.5,15)).orElseThrow();
        assertEquals(HOLD,hold.status());assertEquals(0,new BigDecimal("99.5").compareTo(hold.stop()));
        b.set(15,candle(15,100,104,98,103,1000));
        var hit=evaluator.trailingStop(ctx(b,16),state(LONG,99,15)).orElseThrow();
        assertEquals(PREVIOUS_STOP_TOUCHED,hit.status());assertEquals(0,BigDecimal.valueOf(99).compareTo(hit.stop()));
        assertTrue(evaluator.trailingStop(ctx(b,16),state(LONG,95,14)).isEmpty());
        assertTrue(evaluator.trailingStop(ctx(b,16),null).isEmpty());
    }
    @Test void bollingerSqueezeRequiresPriorCompression() {
        var b=fixture(BOLLINGER_SQUEEZE);
        for(int i=0;i<20;i++)b.set(i,normal(i,i%2==0?95:105,1000));absent(BOLLINGER_SQUEEZE,b);
    }
    @Test void keltnerSqueezeRequiresRelease() {
        var b=fixture(KELTNER_SQUEEZE);b.set(20,candle(20,100,101,99,100.2,1000));absent(KELTNER_SQUEEZE,b);
    }
    @Test void contractionRequiresDecliningVolumeAndWidth() {
        var b=fixture(VOLATILITY_CONTRACTION);b.set(12,candle(12,100,105,95,100,1000));absent(VOLATILITY_CONTRACTION,b);
        b=fixture(VOLATILITY_CONTRACTION);for(int i=10;i<15;i++)b.set(i,candle(i,100,102,99,100,2500));absent(VOLATILITY_CONTRACTION,b);
    }
    @Test void historicalVolatilityRegimeIsDescriptiveNotEntry() {
        var b=fixture(HISTORICAL_VOLATILITY_REGIME);
        assertEquals(Regime.NORMAL,evaluator.volatilityRegime(ctx(b,31)).orElseThrow().regime());
        for(int i=0;i<21;i++)b.set(i,normal(i,100,1000));
        for(int i=21;i<31;i++)b.set(i,normal(i,i%2==0?100:110,1000));
        assertEquals(Regime.HIGH,evaluator.volatilityRegime(ctx(b,31)).orElseThrow().regime());
        b=fixture(HISTORICAL_VOLATILITY_REGIME);
        for(int i=20;i<31;i++)b.set(i,normal(i,100,1000));
        assertEquals(Regime.LOW,evaluator.volatilityRegime(ctx(b,31)).orElseThrow().regime());
        for(int i=0;i<31;i++)b.set(i,normal(i,100,1000));
        assertTrue(evaluator.volatilityRegime(ctx(b,31)).isEmpty());
        assertTrue(evaluator.evaluate(HISTORICAL_VOLATILITY_REGIME,LONG,ctx(b,31)).isEmpty());
    }
    @Test void volatilityExpansionNeedsFreshAtrRatioExpansion() {
        var b=fixture(VOLATILITY_EXPANSION);b.set(21,candle(21,100,104,100,103,1000));absent(VOLATILITY_EXPANSION,b);
    }
    @Test void rangeCompressionRejectsOutsideChildAndEqualBreak() {
        var b=fixture(RANGE_COMPRESSION);b.set(2,candle(2,100,105,99,100,1000));absent(RANGE_COMPRESSION,b);
        b=fixture(RANGE_COMPRESSION);b.set(4,candle(4,101,106,100,105,1000));absent(RANGE_COMPRESSION,b);
    }

    @Test void entryRulesRejectDojiAndMalformedSession() {
        for(var p:entries()) {
            var b=fixture(p);int n=b.size();var x=b.getLast();
            b.set(n-1,candle(n-1,x.close().doubleValue(),x.high().doubleValue(),x.low().doubleValue(),x.close().doubleValue(),x.volume()));
            absent(p,b);
            b=fixture(p);assertTrue(evaluator.evaluate(p,LONG,ctx(b,n+1)).isEmpty());
            assertTrue(evaluator.evaluate(p,LONG,new ScanContext(1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(n*300L-1),b)).isEmpty());
            assertTrue(evaluator.evaluate(p,LONG,ctx(b.subList(0,n-1),n-1)).isEmpty());
            b.removeFirst();assertTrue(evaluator.evaluate(p,LONG,ctx(b,n)).isEmpty());
        }
    }
    @Test void allFifteenHaveUniqueIdsAndNoLegacyScannerRegistration() {
        assertEquals(15,Pattern.values().length);
        assertEquals(15,java.util.Arrays.stream(Pattern.values()).map(Pattern::strategyId).distinct().count());
        assertFalse(ScannerStrategy.class.isAssignableFrom(IntradayVolumeVolatilityResearchBatch.class));
    }

    private static List<Pattern> entries() {
        return List.of(MONEY_FLOW_INDEX,VOLUME_PROFILE_REVERSION,VWAP_BAND_BREAKOUT,ANCHORED_VWAP_RECLAIM,LIQUIDITY_SWEEP,
                ATR_BREAKOUT,BOLLINGER_SQUEEZE,KELTNER_SQUEEZE,VOLATILITY_CONTRACTION,VOLATILITY_EXPANSION,RANGE_COMPRESSION);
    }
    private void positive(Pattern p,Direction d,double entry,double stop,double target) {
        var b=fixture(p);var context=ctx(b,b.size());var o=evaluator.evaluate(p,d,context).orElseThrow();
        assertEquals(o,evaluator.evaluate(p,d,context).orElseThrow());
        assertEquals(p,o.pattern());assertEquals(d,o.direction());
        assertEquals(0,BigDecimal.valueOf(entry).compareTo(o.referencePrice()));
        assertEquals(0,BigDecimal.valueOf(stop).compareTo(o.invalidationPrice()));
        assertEquals(0,BigDecimal.valueOf(target).compareTo(o.hypotheticalTarget()));
    }
    private void absent(Pattern p,List<MarketCandle> b) { assertTrue(evaluator.evaluate(p,LONG,ctx(b,b.size())).isEmpty()); }
    private static PositionState state(Direction d,double stop,int asOf) {
        return new PositionState(1,"RELIANCE-EQ",d,OPEN.plusSeconds(5*300L),OPEN.plusSeconds(asOf*300L),BigDecimal.valueOf(stop));
    }
    private static List<LocalDate> dates() { return List.of("2026-10-21","2026-10-22","2026-10-23","2026-10-26","2026-10-27").stream().map(LocalDate::parse).toList(); }
    private static ArrayList<DeliveryDay> delivery(List<LocalDate> days) {
        var out=new ArrayList<DeliveryDay>();
        for(int i=0;i<days.size();i++){var d=days.get(i);out.add(new DeliveryDay(d,1,"RELIANCE-EQ","NSE",BigDecimal.valueOf(105),3000,i==4?2000:1000,d.atTime(16,0).atZone(IST).toInstant()));}
        return out;
    }

    private static ArrayList<MarketCandle> fixture(Pattern p) {
        var b=new ArrayList<MarketCandle>();
        switch(p) {
            case MONEY_FLOW_INDEX -> {
                for(int i=0;i<15;i++)b.add(normal(i,100-i,1000));
                b.add(candle(15,86,89,86,88,6000));
            }
            case VOLUME_PROFILE_REVERSION -> {
                for(int i=0;i<19;i++)b.add(normal(i,100,1000));
                b.add(normal(19,96,1000));b.add(candle(20,98,99,98,98.5,1000));
            }
            case VWAP_BAND_BREAKOUT,BOLLINGER_SQUEEZE,KELTNER_SQUEEZE -> {
                for(int i=0;i<20;i++) {
                    double price=i%2==0?99.9:100.1;
                    // Keep the previous close inside the preceding VWAP band in the positive fixture.
                    if(p==VWAP_BAND_BREAKOUT)b.add(normal(i,price,1000));
                    else b.add(candle(i,100,100.6,99.4,price,1000));
                }
                if(p==VWAP_BAND_BREAKOUT)b.add(candle(20,100,105,100,104,1250));
                else if(p==BOLLINGER_SQUEEZE)b.add(candle(20,100,104,100,103,1000));
                else b.add(candle(20,100,115,100,115,1000));
            }
            case ANCHORED_VWAP_RECLAIM -> {
                for(int i=0;i<11;i++)b.add(normal(i,100,1000));
                b.set(5,candle(5,105,110,95,105,1000));b.add(candle(11,100,103,100,102,1000));
            }
            case UNUSUAL_VOLUME -> {
                for(int i=0;i<20;i++)b.add(normal(i,100,i%2==0?1000:1200));
                b.add(normal(20,100,3000));
            }
            case LIQUIDITY_SWEEP -> {
                for(int i=0;i<10;i++)b.add(normal(i,100,1000));
                b.add(candle(10,100,101,97,100,1000));b.add(candle(11,100,103,100,102,1000));
            }
            case DELIVERY_VOLUME_BREAKOUT -> {
                for(int i=0;i<10;i++)b.add(normal(i,100,1000));
                b.add(candle(10,100,107,100,106,1000));
            }
            case ATR_BREAKOUT,VOLATILITY_EXPANSION -> {
                for(int i=0;i<21;i++)b.add(normal(i,100,1000));
                if(p==ATR_BREAKOUT)b.add(candle(21,100,103,100,102,1000));
                else b.add(candle(21,100,120,100,119,1000));
            }
            case ATR_TRAILING_STOP -> {
                for(int i=0;i<15;i++)b.add(normal(i,100,1000));
                b.add(candle(15,100,104,100,103,1000));
            }
            case VOLATILITY_CONTRACTION -> {
                for(int i=0;i<15;i++)b.add(candle(i,100,i<5?105:i<10?103:102,i<5?95:i<10?97:99,100,i<5?2000:i<10?1500:1000));
                b.add(candle(15,102,107,100,106,1500));
            }
            case HISTORICAL_VOLATILITY_REGIME -> { for(int i=0;i<31;i++)b.add(normal(i,i%2==0?100:101,1000)); }
            case RANGE_COMPRESSION -> {
                b.add(candle(0,100,105,95,100,1000));
                for(int i=1;i<4;i++)b.add(candle(i,100,102,99,101,1000));
                b.add(candle(4,101,107,100,106,1000));
            }
        }
        return b;
    }
    private static ArrayList<MarketCandle> reflect(List<MarketCandle> b) {
        var out=new ArrayList<MarketCandle>();for(var x:b)out.add(candle(out.size(),200-x.open().doubleValue(),200-x.low().doubleValue(),200-x.high().doubleValue(),200-x.close().doubleValue(),x.volume()));return out;
    }
    private static ScanContext ctx(List<MarketCandle> b,int n){return new ScanContext(1,"RELIANCE-EQ","NSE","FIVE_MINUTE",OPEN.plusSeconds(n*300L),b);}
    private static MarketCandle normal(int i,double p,long volume){return candle(i,p,p+1,p-1,p,volume);}
    private static MarketCandle candle(int i,double o,double h,double l,double c,long volume) {
        var t=OPEN.plusSeconds(i*300L);
        return new MarketCandle(i+1L,1L,"NSE","RELIANCE-EQ","2885",null,"FIVE_MINUTE",t,BigDecimal.valueOf(o),BigDecimal.valueOf(h),BigDecimal.valueOf(l),BigDecimal.valueOf(c),volume,"TEST_FIXTURE",t.plusSeconds(300));
    }

    java.util.List<IntradayAllStrategyReferenceAuditTest.Case> auditCases() {
        return java.util.List.of(
                auditFixture(MONEY_FLOW_INDEX,LONG,88,85,94),
                auditFixture(VOLUME_PROFILE_REVERSION,LONG,98.5,98,100.25),
                auditFixture(VWAP_BAND_BREAKOUT,LONG,104,100,112),
                auditFixture(ANCHORED_VWAP_RECLAIM,LONG,102,99,108),
                auditFixture(LIQUIDITY_SWEEP,LONG,102,97,112),
                auditFixture(ATR_BREAKOUT,LONG,102,100,106),
                auditFixture(BOLLINGER_SQUEEZE,LONG,103,100,109),
                auditFixture(KELTNER_SQUEEZE,LONG,115,100,145),
                auditFixture(VOLATILITY_CONTRACTION,LONG,106,99,120),
                auditFixture(VOLATILITY_EXPANSION,LONG,119,100,157),
                auditFixture(RANGE_COMPRESSION,LONG,106,99,120),
                auditFixture(MONEY_FLOW_INDEX,SHORT,112,115,106),
                auditFixture(VWAP_BAND_BREAKOUT,SHORT,96,100,88),
                auditFixture(ANCHORED_VWAP_RECLAIM,SHORT,98,101,92),
                auditFixture(LIQUIDITY_SWEEP,SHORT,98,103,88),
                auditFixture(ATR_BREAKOUT,SHORT,98,100,94),
                auditFixture(BOLLINGER_SQUEEZE,SHORT,97,100,91),
                auditFixture(KELTNER_SQUEEZE,SHORT,85,100,55),
                auditFixture(VOLATILITY_CONTRACTION,SHORT,94,101,80),
                auditFixture(VOLATILITY_EXPANSION,SHORT,81,100,43),
                auditFixture(RANGE_COMPRESSION,SHORT,94,101,80));
    }

    private IntradayAllStrategyReferenceAuditTest.Case auditFixture(Pattern p,Direction d,double entry,double stop,double target){
        var raw=fixture(p);var bars=d==LONG?raw:reflect(raw);
        return IntradayAllStrategyReferenceAuditTest.Case.of(p.strategyId(),IntradayDirectionalResearchScanner.Direction.valueOf(d.name()),ctx(bars,bars.size()),entry,stop,target);
    }
}
