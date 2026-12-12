package in.aitradingsystem.scanner;

import in.aitradingsystem.marketdata.MarketCandle;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Direction;
import in.aitradingsystem.scanner.IntradayDirectionalResearchScanner.Signal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Research-only catalogue routing for the 103 proposed intraday entries.
 * External source references and availability timestamps are caller-supplied contracts, not verified custody.
 * Existing production risk gates are catalogued, not replaced or reimplemented here.
 */
public final class IntradayResearchIntegration {
    public enum Route { CANDLE_ENTRY, DAILY_ENTRY, UNIVERSE_ENTRY, DELIVERY_ENTRY, BORROW_ENTRY,
        ANALYTICS, POSITION_CONTROL, PORTFOLIO_CONTROL, EXECUTION_RESEARCH, EXISTING_RISK_GATE }
    public record CatalogueEntry(String strategyId,Route route,String adapter) {}
    public record SourceStamp(String sourceReference,Instant availableAt) {
        boolean availableBy(Instant cutoff){
            return cutoff!=null&&sourceReference!=null&&!sourceReference.isBlank()
                    &&availableAt!=null&&!availableAt.isAfter(cutoff);
        }
    }
    public record DailyInput(SourceStamp source,List<LocalDate> expectedSessions,List<MarketCandle> history) {
        public DailyInput { expectedSessions=expectedSessions==null?List.of():List.copyOf(expectedSessions);
            history=history==null?List.of():List.copyOf(history); }
    }
    public record DeliveryInput(SourceStamp source,List<LocalDate> expectedSessions,
            List<IntradayVolumeVolatilityResearchBatch.DeliveryDay> history) {
        public DeliveryInput { expectedSessions=expectedSessions==null?List.of():List.copyOf(expectedSessions);
            history=history==null?List.of():List.copyOf(history); }
    }
    public record UniverseInput(SourceStamp source,Set<Long> expectedInstruments,List<ScanContext> contexts) {
        public UniverseInput { expectedInstruments=expectedInstruments==null?Set.of():Set.copyOf(expectedInstruments);
            contexts=contexts==null?List.of():List.copyOf(contexts); }
    }
    public enum Status { OBSERVATIONS, NO_OBSERVATION_OR_REJECTED_INPUT, MISSING_OR_FUTURE_INPUT, UNSUPPORTED_RULE, INVALID_CONTEXT, EVALUATOR_ERROR }
    public record EntryReading(Status status,List<Signal> signals) {
        public EntryReading {signals=List.copyOf(signals);
            if(status==null||(status==Status.OBSERVATIONS)!=!signals.isEmpty())throw new IllegalArgumentException("inconsistent reading");}
    }

    private final IntradayDirectionalResearchScanner candleScanner=new IntradayDirectionalResearchScanner();
    private final IntradayVolumeVolatilityResearchBatch volume=new IntradayVolumeVolatilityResearchBatch();
    private final IntradayFinalRiskResearch risk=new IntradayFinalRiskResearch();
    private final IntradayFinalEntryResearch finalEntry=new IntradayFinalEntryResearch();
    private final Map<String,CatalogueEntry> catalogue=buildCatalogue();

    public List<CatalogueEntry> catalogue(){return List.copyOf(catalogue.values());}
    public IntradayDirectionalResearchScanner.Reading candleEntry(String id,Direction direction,ScanContext context){
        return candleScanner.evaluate(id,direction,context);
    }

    /** Single-session daily input. Snapshot must have been available at the session open.
     * The underlying evaluators enforce instrument, dates, count and prior-session boundaries.
     */
    public EntryReading dailyEntry(String id,ScanContext context,DailyInput input){
        if(!hasRoute(id,Route.DAILY_ENTRY))return empty(Status.UNSUPPORTED_RULE);
        var bars=IntradayFinalEntryResearch.validated(context,1);
        if(bars.isEmpty())return empty(Status.INVALID_CONTEXT);
        if(input==null||input.source()==null||!input.source().availableBy(bars.getFirst().candleTime())
                ||input.expectedSessions().isEmpty()||input.expectedSessions().size()!=input.history().size())
            return empty(Status.MISSING_OR_FUTURE_INPUT);
        for(int i=0;i<input.history().size();i++){
            var d=input.history().get(i);
            if(d.candleTime()==null||!d.candleTime().isBefore(bars.getFirst().candleTime())
                    ||!d.candleTime().atZone(IntradayFinalEntryResearch.INDIA).toLocalDate().equals(input.expectedSessions().get(i)))
                return empty(Status.MISSING_OR_FUTURE_INPUT);
        }
        return guarded(()->{
            if("STR-218".equals(id)){
                if(input.history().size()!=1)return empty(Status.MISSING_OR_FUTURE_INPUT);
                return entry(finalEntry.gapDown(context,input.expectedSessions().getFirst(),input.history().getFirst())
                        .map(o->fromFinal(o,context)).stream().toList());
            }
            Optional<ScanCandidate> candidate=switch(id){
                case "STR-017" -> new IntradayWeekHighMomentumResearch().evaluate(context,input.expectedSessions(),input.history());
                case "STR-026" -> new IntradayWeekHighBreakoutResearch().evaluate(context,input.expectedSessions(),input.history());
                case "STR-035" -> new IntradayMultiDayHighBreakoutResearch().evaluate(context,input.expectedSessions(),input.history());
                case "STR-033","STR-042","STR-043" -> {
                    if(input.history().size()!=1)yield Optional.empty();
                    LocalDate date=input.expectedSessions().getFirst();var d=input.history().getFirst();
                    yield switch(id){
                        case "STR-033" -> new IntradayPivotBreakoutResearch().evaluate(context,date,d);
                        case "STR-042" -> new IntradayGapFillReversionResearch().evaluate(context,date,d);
                        default -> new IntradayOvernightReversalResearch().evaluate(context,date,d);
                    };
                }
                default -> Optional.empty();
            };
            return entry(candidate.map(o->fromLong(id,o,context)).stream().toList());
        });
    }

    /** Cross-sectional input must enumerate the complete expected universe and common evaluation cutoff. */
    public EntryReading universeEntry(String id,UniverseInput input){
        if(!hasRoute(id,Route.UNIVERSE_ENTRY))return empty(Status.UNSUPPORTED_RULE);
        if(input==null||input.source()==null||input.contexts().isEmpty()
                ||input.expectedInstruments().size()!=input.contexts().size())return empty(Status.MISSING_OR_FUTURE_INPUT);
        Instant cutoff=input.contexts().getFirst().evaluatedAt();
        if(!input.source().availableBy(cutoff))return empty(Status.MISSING_OR_FUTURE_INPUT);
        var contexts=new LinkedHashMap<Long,ScanContext>();
        for(var c:input.contexts()){
            if(!cutoff.equals(c.evaluatedAt())||IntradayFinalEntryResearch.validated(c,1).isEmpty()
                    ||contexts.putIfAbsent(c.instrumentId(),c)!=null)return empty(Status.INVALID_CONTEXT);
        }
        if(!contexts.keySet().equals(input.expectedInstruments()))return empty(Status.MISSING_OR_FUTURE_INPUT);
        return guarded(()->{
            List<ScanCandidate> candidates="STR-014".equals(id)
                    ?new IntradayRelativeStrengthRotationResearch().evaluate(input.expectedInstruments(),input.contexts())
                    :new IntradayCrossSectionalMomentumResearch().evaluate(input.expectedInstruments(),input.contexts());
            var results=new ArrayList<Signal>();
            for(var candidate:candidates)results.add(fromLong(id,candidate,contexts.get(candidate.instrumentId())));
            return entry(results);
        });
    }

    public EntryReading deliveryEntry(ScanContext context,DeliveryInput input){
        var bars=IntradayFinalEntryResearch.validated(context,1);
        if(bars.isEmpty())return empty(Status.INVALID_CONTEXT);
        if(input==null||input.source()==null||!input.source().availableBy(bars.getFirst().candleTime())
                ||input.expectedSessions().size()!=5||input.history().size()!=5)
            return empty(Status.MISSING_OR_FUTURE_INPUT);
        return guarded(()->entry(volume.deliveryBreakout(context,input.expectedSessions(),input.history()).map(o->
                new Signal(o.pattern().strategyId(),Direction.LONG,o.instrumentId(),o.tradingSymbol(),
                        context.exchange(),context.interval(),o.candleTime(),context.evaluatedAt(),
                        o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons())).stream().toList()));
    }

    public EntryReading borrowEntry(ScanContext context,IntradayFinalEntryResearch.BorrowEvidence evidence,long quantity){
        if(IntradayFinalEntryResearch.validated(context,1).isEmpty())return empty(Status.INVALID_CONTEXT);
        if(evidence==null||evidence.observedAt()==null||evidence.observedAt().isAfter(context.evaluatedAt()))
            return empty(Status.MISSING_OR_FUTURE_INPUT);
        return guarded(()->entry(finalEntry.borrowEligibleShort(context,evidence,quantity)
                .map(o->fromFinal(o,context)).stream().toList()));
    }

    // Analytics and position/portfolio controls retain distinct result types. None is an order approval.
    public Optional<IntradayVolumeVolatilityResearchBatch.VolumeAlert> unusualVolume(ScanContext c){return volume.unusualVolume(c);}
    public Optional<IntradayVolumeVolatilityResearchBatch.RegimeReading> volatilityRegime(ScanContext c){return volume.volatilityRegime(c);}
    public Optional<IntradayVolumeVolatilityResearchBatch.StopUpdate> trailingStop(ScanContext c,IntradayVolumeVolatilityResearchBatch.PositionState p){return volume.trailingStop(c,p);}
    public Optional<IntradayFinalRiskResearch.VolatilityTarget> volatilityTarget(ScanContext c,double target){return risk.volatilityTarget(c,target);}
    public Optional<IntradayFinalRiskResearch.RangeForecast> rangeForecast(ScanContext c){return risk.rangeForecast(c);}
    public Optional<IntradayFinalRiskResearch.ExitReading> timeExit(Instant entered,Instant cutoff,Duration maxHolding){return risk.timeExit(entered,cutoff,maxHolding);}
    public Optional<IntradayFinalRiskResearch.CorrelationReading> correlation(ScanContext c,Direction d,
            List<IntradayFinalRiskResearch.Holding> holdings,double maxAllowed,SourceStamp portfolio){
        if(c==null||d==null||portfolio==null||!portfolio.availableBy(c.evaluatedAt()))return Optional.empty();
        return risk.correlation(c,IntradayFinalEntryResearch.Direction.valueOf(d.name()),holdings,maxAllowed);
    }
    public Optional<IntradayFinalRiskResearch.SizingReading> volatilitySizing(ScanContext c,BigDecimal budget,BigDecimal cap){return risk.volatilitySizing(c,budget,cap);}
    public Optional<IntradayFinalRiskResearch.GapReading> gapRisk(ScanContext c,DailyInput daily,BigDecimal maxFraction){
        var bars=IntradayFinalEntryResearch.validated(c,1);
        if(bars.isEmpty()||daily==null||daily.source()==null||!daily.source().availableBy(bars.getFirst().candleTime())
                ||daily.expectedSessions().size()!=1||daily.history().size()!=1)return Optional.empty();
        return risk.gapRisk(c,daily.expectedSessions().getFirst(),daily.history().getFirst(),maxFraction);
    }
    public Optional<IntradayFinalRiskResearch.LiquidityReading> liquidity(ScanContext c,Direction d,
            IntradayFinalRiskResearch.Quote quote,long quantity,BigDecimal spread,BigDecimal turnover,SourceStamp source){
        if(c==null||d==null||source==null||!source.availableBy(c.evaluatedAt()))return Optional.empty();
        return risk.liquidity(c,IntradayFinalEntryResearch.Direction.valueOf(d.name()),quote,quantity,spread,turnover);
    }
    public Optional<IntradayFinalRiskResearch.ParticipationReading> participation(ScanContext c,BigDecimal fraction,long reserved){return risk.participation(c,fraction,reserved);}
    public Optional<IntradayFinalRiskResearch.SliceReading> slice(long quantity,long cap,int maxSlices){return risk.slice(quantity,cap,maxSlices);}

    private Map<String,CatalogueEntry> buildCatalogue(){
        var m=new LinkedHashMap<String,CatalogueEntry>();
        for(var d:candleScanner.definitions())add(m,d.strategyId(),Route.CANDLE_ENTRY,"candleEntry");
        for(String id:List.of("STR-017","STR-026","STR-033","STR-035","STR-042","STR-043","STR-218"))add(m,id,Route.DAILY_ENTRY,"dailyEntry");
        for(String id:List.of("STR-014","STR-023"))add(m,id,Route.UNIVERSE_ENTRY,"universeEntry");
        add(m,"STR-073",Route.DELIVERY_ENTRY,"deliveryEntry");add(m,"STR-220",Route.BORROW_ENTRY,"borrowEntry");
        add(m,"STR-071",Route.ANALYTICS,"unusualVolume");add(m,"STR-079",Route.ANALYTICS,"volatilityRegime");
        add(m,"STR-082",Route.ANALYTICS,"volatilityTarget");add(m,"STR-083",Route.ANALYTICS,"rangeForecast");
        add(m,"STR-075",Route.POSITION_CONTROL,"trailingStop");add(m,"STR-223",Route.POSITION_CONTROL,"timeExit");
        add(m,"STR-225",Route.PORTFOLIO_CONTROL,"correlation");add(m,"STR-226",Route.PORTFOLIO_CONTROL,"volatilitySizing");
        add(m,"STR-228",Route.EXECUTION_RESEARCH,"gapRisk");add(m,"STR-229",Route.EXECUTION_RESEARCH,"liquidity");
        add(m,"STR-230",Route.EXECUTION_RESEARCH,"participation");add(m,"STR-231",Route.EXECUTION_RESEARCH,"slice");
        add(m,"STR-221",Route.EXISTING_RISK_GATE,"RISK_PRICE_LEVELS+MIN_REWARD_RISK");
        add(m,"STR-222",Route.EXISTING_RISK_GATE,"TRAILING_PROTECTION_POLICY");
        add(m,"STR-224",Route.EXISTING_RISK_GATE,"RISK_GROSS_EXPOSURE+MAX_ORDER_NOTIONAL");
        add(m,"STR-227",Route.EXISTING_RISK_GATE,"RISK_DAILY_LOSS+EMERGENCY_STOP");
        add(m,"STR-232",Route.EXISTING_RISK_GATE,"PAPER_RECONCILIATION");
        return Collections.unmodifiableMap(m);
    }
    private static void add(Map<String,CatalogueEntry> m,String id,Route r,String adapter){
        if(m.putIfAbsent(id,new CatalogueEntry(id,r,adapter))!=null)throw new IllegalStateException("duplicate "+id);
    }
    private boolean hasRoute(String id,Route route){return catalogue.containsKey(id)&&catalogue.get(id).route()==route;}
    private static EntryReading empty(Status s){return new EntryReading(s,List.of());}
    private static EntryReading entry(List<Signal> signals){return signals.isEmpty()?empty(Status.NO_OBSERVATION_OR_REJECTED_INPUT):new EntryReading(Status.OBSERVATIONS,signals);}
    private static EntryReading guarded(Supplier<EntryReading> evaluator){try{return evaluator.get();}catch(RuntimeException ex){return empty(Status.EVALUATOR_ERROR);}}
    private static Signal fromLong(String id,ScanCandidate o,ScanContext c){
        if(c==null||o.instrumentId()!=c.instrumentId()||!o.tradingSymbol().equals(c.tradingSymbol())
                ||!o.candleTime().equals(c.candles().getLast().candleTime()))throw new IllegalArgumentException("identity mismatch");
        return new Signal(id,Direction.LONG,o.instrumentId(),o.tradingSymbol(),c.exchange(),c.interval(),o.candleTime(),
                c.evaluatedAt(),o.referencePrice(),o.suggestedStop(),o.suggestedTarget(),o.reasons());
    }
    private static Signal fromFinal(IntradayFinalEntryResearch.Observation o,ScanContext c){
        return new Signal(o.rule().strategyId(),Direction.valueOf(o.direction().name()),o.instrumentId(),o.tradingSymbol(),
                c.exchange(),c.interval(),o.candleTime(),c.evaluatedAt(),o.referencePrice(),o.invalidationPrice(),o.hypotheticalTarget(),o.reasons());
    }
}
