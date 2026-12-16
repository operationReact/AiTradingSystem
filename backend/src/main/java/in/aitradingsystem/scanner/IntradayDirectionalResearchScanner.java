package in.aitradingsystem.scanner;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Explicitly opted-in, single-instrument research dispatcher.
 * This is not a Spring bean, legacy ScannerStrategy, production registry, order adapter or risk approval.
 * Multi-instrument, daily, delivery, borrow and position/risk inputs require separate typed adapters.
 */
public final class IntradayDirectionalResearchScanner {
    public enum Direction { LONG, SHORT }
    public record Definition(String strategyId,int minimumCandles,Set<Direction> directions) {
        public Definition { directions=Set.copyOf(directions); }
    }
    public record Signal(String strategyId,Direction direction,long instrumentId,String tradingSymbol,
            String exchange,String interval,Instant candleTime,Instant evaluatedAt,
            BigDecimal referencePrice,BigDecimal invalidationPrice,BigDecimal hypotheticalTarget,List<String> reasons) {
        public Signal {
            reasons=List.copyOf(reasons);
            if(strategyId==null||direction==null||instrumentId<1||tradingSymbol==null||exchange==null
                    ||interval==null||candleTime==null||evaluatedAt==null||!candleTime.isBefore(evaluatedAt)
                    ||referencePrice==null||invalidationPrice==null||hypotheticalTarget==null
                    ||referencePrice.signum()<=0||invalidationPrice.signum()<=0||hypotheticalTarget.signum()<=0)
                throw new IllegalArgumentException("invalid research signal");
            boolean valid=direction==Direction.LONG
                    ?invalidationPrice.compareTo(referencePrice)<0&&hypotheticalTarget.compareTo(referencePrice)>0
                    :invalidationPrice.compareTo(referencePrice)>0&&hypotheticalTarget.compareTo(referencePrice)<0;
            if(!valid)throw new IllegalArgumentException("direction and price levels disagree");
        }
    }
    public enum Status { OBSERVATION, NO_OBSERVATION, UNSUPPORTED_RULE, UNSUPPORTED_DIRECTION, INVALID_CONTEXT, EVALUATOR_ERROR }
    public record Reading(Status status,Optional<Signal> signal) {
        public Reading {
            if(status==null||signal==null||(status==Status.OBSERVATION)!=signal.isPresent())
                throw new IllegalArgumentException("inconsistent research result");
        }
    }
    private record Entry(Definition definition,BiFunction<Direction,PreparedSession,Optional<Signal>> evaluator) {}
    private final Map<String,Entry> entries;
    public IntradayDirectionalResearchScanner(){
        Map<String,Entry> m=new LinkedHashMap<>();
        addLong(m,"STR-002",new EmaCrossResearchStrategy());
        addLong(m,"STR-003",new IntradaySupertrendResearchStrategy());
        addLong(m,"STR-004",new IntradayAdxResearchStrategy());
        addLong(m,"STR-005",new IntradayMacdResearchStrategy());
        addLong(m,"STR-006",new IntradayIchimokuResearchStrategy());
        addLong(m,"STR-007",new IntradayParabolicSarResearchStrategy());
        addLong(m,"STR-008",new IntradayDonchianResearchStrategy());
        addLong(m,"STR-009",new IntradayMultiTimeframeResearchStrategy());
        addLong(m,"STR-010",new IntradayEmaPullbackResearchStrategy());
        addLong(m,"STR-011",new IntradayAnchoredVwapResearchStrategy());
        addLong(m,"STR-012",new IntradayMarketStructureResearchStrategy());
        addLong(m,"STR-013",new IntradayRsiMomentumResearchStrategy());
        addLong(m,"STR-015",new IntradayRocAccelerationResearchStrategy());
        addLong(m,"STR-016",new IntradayMacdSignalResearchStrategy());
        addLong(m,"STR-018",new IntradayStochasticMomentumResearchStrategy());
        addLong(m,"STR-019",new IntradayMomentumDivergenceResearchStrategy());
        addLong(m,"STR-020",new IntradayMomentumIgnitionResearchStrategy());
        addLong(m,"STR-021",new IntradayTrendContinuationResearchStrategy());
        addLong(m,"STR-022",new IntradayTsiMomentumResearchStrategy());
        addLong(m,"STR-025",new IntradayDonchianBreakoutResearchStrategy());
        addLong(m,"STR-027",new IntradayVolatilityBreakoutResearchStrategy());
        addLong(m,"STR-028",new IntradayConsolidationBreakoutResearchStrategy());
        addLong(m,"STR-029",new IntradayDarvasBoxResearchStrategy());
        addLong(m,"STR-030",new IntradayFlagBreakoutResearchStrategy());
        addLong(m,"STR-031",new IntradayTriangleBreakoutResearchStrategy());
        addLong(m,"STR-032",new IntradayCupHandleResearchStrategy());
        addLong(m,"STR-034",new IntradayRangeExpansionBreakoutResearchStrategy());
        addLong(m,"STR-038",new IntradayBollingerReversionResearchStrategy());
        addLong(m,"STR-039",new IntradayVwapReclaimResearchStrategy());
        addLong(m,"STR-040",new IntradayZScoreReversionResearchStrategy());
        addLong(m,"STR-041",new IntradayKeltnerReversionResearchStrategy());
        addLong(m,"STR-044",new IntradayShortTermOversoldResearchStrategy());
        addLong(m,"STR-045",new IntradayDistanceMaReversionResearchStrategy());
        addLong(m,"STR-046",new IntradayPanicReversionResearchStrategy());
        // Existing exact catalogue mappings, evaluated on the same validated session prefix.
        addLong(m,"STR-024",new OpeningRangeBreakoutStrategy());
        addLong(m,"STR-036",new RsiReversalStrategy());
        var fade=new IntradayRsiOverboughtFadeResearch();
        add(m,new Definition("STR-037",30,Set.of(Direction.SHORT)),(d,c)->fade.evaluate(c).map(o->
                signal("STR-037",d,c,o.instrumentId(),o.tradingSymbol(),o.candleTime(),o.referencePrice(),
                        o.invalidationAbove(),o.hypotheticalTargetBelow(),o.reasons())));
        var price=new IntradayPriceActionResearchBatch();
        for(var p:IntradayPriceActionResearchBatch.Pattern.values()){
            var dirs=directions(p.supports(IntradayPriceActionResearchBatch.Direction.LONG),p.supports(IntradayPriceActionResearchBatch.Direction.SHORT));
            addPrepared(m,new Definition(p.strategyId(),p.minimumCandles(),dirs),(d,prepared)->
                    price.evaluatePrepared(p,IntradayPriceActionResearchBatch.Direction.valueOf(d.name()),prepared).map(o->
                            signal(o.pattern().strategyId(),Direction.valueOf(o.direction().name()),prepared.context(),o.instrumentId(),o.tradingSymbol(),
                                    o.candleTime(),o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons())));
        }
        var structure=new IntradayStructureVolumeResearchBatch();
        for(var p:IntradayStructureVolumeResearchBatch.Pattern.values()){
            var dirs=directions(p.supports(IntradayStructureVolumeResearchBatch.Direction.LONG),p.supports(IntradayStructureVolumeResearchBatch.Direction.SHORT));
            addPrepared(m,new Definition(p.strategyId(),p.minimumCandles(),dirs),(d,prepared)->
                    structure.evaluatePrepared(p,IntradayStructureVolumeResearchBatch.Direction.valueOf(d.name()),prepared).map(o->
                            signal(o.pattern().strategyId(),Direction.valueOf(o.direction().name()),prepared.context(),o.instrumentId(),o.tradingSymbol(),
                                    o.candleTime(),o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons())));
        }
        var volume=new IntradayVolumeVolatilityResearchBatch();
        for(var p:IntradayVolumeVolatilityResearchBatch.Pattern.values()){
            if(switch(p){case UNUSUAL_VOLUME,DELIVERY_VOLUME_BREAKOUT,ATR_TRAILING_STOP,HISTORICAL_VOLATILITY_REGIME -> true;default -> false;})continue;
            var dirs=directions(p.supports(IntradayVolumeVolatilityResearchBatch.Direction.LONG),p.supports(IntradayVolumeVolatilityResearchBatch.Direction.SHORT));
            addPrepared(m,new Definition(p.strategyId(),p.minimumCandles(),dirs),(d,prepared)->
                    volume.evaluatePrepared(p,IntradayVolumeVolatilityResearchBatch.Direction.valueOf(d.name()),prepared).map(o->
                            signal(o.pattern().strategyId(),Direction.valueOf(o.direction().name()),prepared.context(),o.instrumentId(),o.tradingSymbol(),
                                    o.candleTime(),o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons())));
        }
        var finalEntry=new IntradayFinalEntryResearch();
        for(var p:IntradayFinalEntryResearch.Rule.values()){
            if(p==IntradayFinalEntryResearch.Rule.GAP_DOWN_CONTINUATION||p==IntradayFinalEntryResearch.Rule.BORROW_ELIGIBLE_SHORT)continue;
            var dirs=p==IntradayFinalEntryResearch.Rule.SMA_CROSS?Set.of(Direction.LONG,Direction.SHORT):Set.of(Direction.SHORT);
            add(m,new Definition(p.strategyId(),p.minimumCandles(),dirs),(d,c)->
                    finalEntry.evaluate(p,IntradayFinalEntryResearch.Direction.valueOf(d.name()),c).map(o->
                            signal(o.rule().strategyId(),Direction.valueOf(o.direction().name()),c,o.instrumentId(),o.tradingSymbol(),
                                    o.candleTime(),o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons())));
        }
        entries=Collections.unmodifiableMap(m);
    }
    public List<Definition> definitions(){return entries.values().stream().map(Entry::definition).toList();}
    public Reading evaluate(String strategyId,Direction direction,ScanContext context){
        Entry entry=entries.get(strategyId);
        if(entry==null)return empty(Status.UNSUPPORTED_RULE);
        if(direction==null||!entry.definition().directions().contains(direction))return empty(Status.UNSUPPORTED_DIRECTION);
        return evaluatePrepared(strategyId,direction,prepare(context));
    }

    /** Immutable session prefix, constructible only after full validation. Scope: one input batch. */
    static final class PreparedSession {
        private final ScanContext context;
        private List<OrientedResearchBar> longGeometry,shortGeometry;
        private PreparedSession(ScanContext context){this.context=context;}
        // Lazy per-direction feature reuse, scoped to this immutable validated prefix.
        // Synchronization also makes accidental concurrent consumers safe.
        synchronized List<OrientedResearchBar> geometry(boolean isLong){
            if(isLong){
                if(longGeometry==null)longGeometry=context.candles().stream()
                        .map(b->OrientedResearchBar.of(b,true)).toList();
                return longGeometry;
            }
            if(shortGeometry==null)shortGeometry=context.candles().stream()
                    .map(b->OrientedResearchBar.of(b,false)).toList();
            return shortGeometry;
        }
        ScanContext context(){return context;}
        int size(){return context.candles().size();}
        Instant candleTime(){return context.candles().getLast().candleTime();}
    }

    static PreparedSession prepare(ScanContext context){
        // No validation bypass: all identity, chronology, freshness and price checks are retained.
        var bars=IntradayFinalEntryResearch.validated(context,1);
        if(bars.isEmpty())return null;
        return new PreparedSession(new ScanContext(context.instrumentId(),context.tradingSymbol(),
                context.exchange(),context.interval(),context.evaluatedAt(),bars));
    }

    Reading evaluatePrepared(String strategyId,Direction direction,PreparedSession prepared){
        Entry entry=entries.get(strategyId);
        if(entry==null)return empty(Status.UNSUPPORTED_RULE);
        if(direction==null||!entry.definition().directions().contains(direction))return empty(Status.UNSUPPORTED_DIRECTION);
        if(prepared==null)return empty(Status.INVALID_CONTEXT);
        var context=prepared.context;
        var b=context.candles();
        if(b.size()<entry.definition().minimumCandles())return empty(Status.NO_OBSERVATION);
        try{
            var result=entry.evaluator().apply(direction,prepared);
            if(result.isEmpty())return empty(Status.NO_OBSERVATION);
            var s=result.orElseThrow();
            if(!strategyId.equals(s.strategyId())||s.direction()!=direction
                    ||s.instrumentId()!=context.instrumentId()||!s.tradingSymbol().equals(context.tradingSymbol())
                    ||!s.candleTime().equals(b.getLast().candleTime()))return empty(Status.EVALUATOR_ERROR);
            return new Reading(Status.OBSERVATION,result);
        }catch(RuntimeException ex){
            // Explicit failure distinct from absence of a signal; never fabricate a candidate.
            return empty(Status.EVALUATOR_ERROR);
        }
    }
    private static Reading empty(Status status){return new Reading(status,Optional.empty());}
    private static Set<Direction> directions(boolean l,boolean s){
        return l&&s?Set.of(Direction.LONG,Direction.SHORT):l?Set.of(Direction.LONG):s?Set.of(Direction.SHORT):Set.of();
    }
    private static void add(Map<String,Entry> m,Definition def,BiFunction<Direction,ScanContext,Optional<Signal>> fn){
        addPrepared(m,def,(d,p)->fn.apply(d,p.context()));
    }
    private static void addPrepared(Map<String,Entry> m,Definition def,BiFunction<Direction,PreparedSession,Optional<Signal>> fn){
        if(def.directions().isEmpty()||m.putIfAbsent(def.strategyId(),new Entry(def,fn))!=null)
            throw new IllegalStateException("invalid or duplicate strategy "+def.strategyId());
    }
    private static void addLong(Map<String,Entry> m,String id,ScannerStrategy strategy){
        if(!strategy.descriptor().longCapable()||strategy.descriptor().shortCapable())
            throw new IllegalStateException("legacy adapter must be long-only");
        add(m,new Definition(id,strategy.minimumCandles(),Set.of(Direction.LONG)),(d,c)->strategy.evaluate(c).map(o->
                signal(id,d,c,o.instrumentId(),o.tradingSymbol(),o.candleTime(),o.referencePrice(),
                        o.suggestedStop(),o.suggestedTarget(),o.reasons())));
    }
    private static Signal signal(String id,Direction direction,ScanContext ctx,long instrument,String symbol,
            Instant candle,BigDecimal entry,BigDecimal stop,BigDecimal target,List<String> reasons){
        return new Signal(id,direction,instrument,symbol,ctx.exchange(),ctx.interval(),candle,ctx.evaluatedAt(),entry,stop,target,reasons);
    }
}
