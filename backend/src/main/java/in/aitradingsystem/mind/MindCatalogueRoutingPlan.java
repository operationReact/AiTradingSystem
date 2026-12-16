package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import in.aitradingsystem.scanner.IntradayResearchIntegration;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Read-only research planning inventory. Routes are proposed workloads, not
 * activation, certification, market suitability, data entitlement or order authority.
 * Derive the inventory from the canonical catalogue and actual typed research adapters.
 */
public final class MindCatalogueRoutingPlan {
    public enum Workload {
        CANDLE_ENTRY, DAILY_CONTEXT_ENTRY, UNIVERSE_ENTRY, DELIVERY_ENTRY, BORROW_ENTRY,
        CANDLE_ANALYTICS, POSITION_CONTROL, PORTFOLIO_CONTROL, EXECUTION_RESEARCH, EXISTING_RISK_GATE,
        CORPORATE_EVENT, MARKET_REGIME, MICROSTRUCTURE, STATISTICAL_ARBITRAGE,
        FUNDAMENTAL, FACTOR_PORTFOLIO, MODEL_RESEARCH, DERIVATIVES
    }
    public enum Trigger {
        CLOSED_CANDLE, CLOSED_CANDLE_WITH_PRIOR_CONTEXT, COMPLETE_UNIVERSE_SNAPSHOT,
        CLOSED_CANDLE_WITH_DELIVERY_HISTORY, FRESH_BORROW_EVIDENCE_AND_CANDLE,
        POSITION_OR_CLOCK_EVENT, PORTFOLIO_SNAPSHOT, ORDER_REVIEW, EXISTING_RISK_EVENT,
        VERIFIED_CORPORATE_EVENT, VERIFIED_REGIME_SNAPSHOT, VERIFIED_DEPTH_EVENT,
        MATCHED_HISTORICAL_UNIVERSE, FUNDAMENTAL_UPDATE, REBALANCE_SNAPSHOT,
        OFFLINE_MODEL_RESEARCH, CONTRACT_SPECIFIC_SNAPSHOT
    }
    public enum Evidence { TYPED_RESEARCH_ROUTE, ADDITIONAL_DATA_REQUIRED, SEPARATE_RESEARCH_ROUTE }
    public record Item(String strategyId,String name,String family,Workload workload,Trigger trigger,
                       Evidence evidence,List<String> declaredInputs) {
        public Item {declaredInputs=List.copyOf(declaredInputs);}
    }
    public record Plan(List<Item> items) {
        public Plan {items=List.copyOf(items);}
        public Map<Workload,Long> counts(){
            return Map.copyOf(items.stream().collect(Collectors.groupingBy(Item::workload,Collectors.counting())));
        }
        // This is an inventory, not a list of strategies approved to execute.
        public List<Item> forTrigger(Trigger trigger){
            if(trigger==null)return List.of();
            return items.stream().filter(i->i.trigger()==trigger).toList();
        }
    }

    public Plan build(ObjectMapper mapper) throws IOException {
        try(var in=MindCatalogueRoutingPlan.class.getResourceAsStream("/intraday/intraday-strategy-classification.v1.json")){
            if(in==null)throw new IllegalStateException("catalogue missing");
            return build(mapper.readTree(in),new IntradayResearchIntegration().catalogue());
        }
    }

    Plan build(JsonNode root,List<IntradayResearchIntegration.CatalogueEntry> typedRoutes){
        var entries=root.path("entries");
        if(!entries.isArray())throw new IllegalArgumentException("catalogue entries missing");
        var routes=typedRoutes.stream().collect(Collectors.toUnmodifiableMap(
                IntradayResearchIntegration.CatalogueEntry::strategyId,IntradayResearchIntegration.CatalogueEntry::route));
        var seen=new HashSet<String>();
        var matched=new HashSet<String>();
        var result=new ArrayList<Item>();
        for(var row:entries){
            String id=row.path("strategyId").asText("");
            if(!id.matches("strategy\\.STR-[0-9]{3}")||!seen.add(id))throw new IllegalArgumentException("invalid or duplicate catalogue ID");
            String family=row.path("family").asText("");
            String classification=row.path("intradayEligibilityProposal").asText("");
            var inputs=new ArrayList<String>();
            row.path("requiredMarketData").forEach(n->inputs.add(n.asText()));
            if(inputs.isEmpty()||inputs.stream().anyMatch(String::isBlank))throw new IllegalArgumentException("missing declared inputs "+id);
            var route=routes.get(id.substring("strategy.".length()));
            Workload workload;
            Evidence evidence;
            switch(classification){
                case "ELIGIBLE_PROPOSED" -> {
                    if(route==null)throw new IllegalArgumentException("missing typed route "+id);
                    matched.add(id.substring("strategy.".length()));
                    workload=switch(route){
                        case CANDLE_ENTRY -> Workload.CANDLE_ENTRY;
                        case DAILY_ENTRY -> Workload.DAILY_CONTEXT_ENTRY;
                        case UNIVERSE_ENTRY -> Workload.UNIVERSE_ENTRY;
                        case DELIVERY_ENTRY -> Workload.DELIVERY_ENTRY;
                        case BORROW_ENTRY -> Workload.BORROW_ENTRY;
                        case ANALYTICS -> Workload.CANDLE_ANALYTICS;
                        case POSITION_CONTROL -> Workload.POSITION_CONTROL;
                        case PORTFOLIO_CONTROL -> Workload.PORTFOLIO_CONTROL;
                        case EXECUTION_RESEARCH -> Workload.EXECUTION_RESEARCH;
                        case EXISTING_RISK_GATE -> Workload.EXISTING_RISK_GATE;
                    };
                    evidence=Evidence.TYPED_RESEARCH_ROUTE;
                }
                case "INTRADAY_HORIZON_BUT_DATA_BLOCKED" -> {
                    if(route!=null)throw new IllegalArgumentException("unexpected typed route "+id);
                    workload=switch(family){
                        case "Event Driven" -> Workload.CORPORATE_EVENT;
                        case "Market Regime & Macro" -> Workload.MARKET_REGIME;
                        case "Market Microstructure" -> Workload.MICROSTRUCTURE;
                        default -> throw new IllegalArgumentException("unmapped intraday family "+family);
                    };
                    evidence=Evidence.ADDITIONAL_DATA_REQUIRED;
                }
                case "NOT_INTRADAY" -> {
                    if(route!=null)throw new IllegalArgumentException("unexpected typed route "+id);
                    workload=switch(family){
                        case "Statistical Arbitrage" -> Workload.STATISTICAL_ARBITRAGE;
                        case "Fundamental & Multibagger" -> Workload.FUNDAMENTAL;
                        case "Factor & Portfolio" -> Workload.FACTOR_PORTFOLIO;
                        case "AI & Machine Learning" -> Workload.MODEL_RESEARCH;
                        case "Futures","Options — Directional","Options — Volatility","Options — Hedging" -> Workload.DERIVATIVES;
                        default -> throw new IllegalArgumentException("unmapped research family "+family);
                    };
                    evidence=Evidence.SEPARATE_RESEARCH_ROUTE;
                }
                default -> throw new IllegalArgumentException("unmapped classification "+classification);
            }
            result.add(new Item(id,row.path("name").asText(),family,workload,trigger(workload),evidence,inputs));
        }
        if(!matched.equals(routes.keySet())||result.size()!=root.path("totalStrategies").asInt(-1))
            throw new IllegalArgumentException("catalogue coverage mismatch");
        return new Plan(result);
    }

    private static Trigger trigger(Workload w){
        return switch(w){
            case CANDLE_ENTRY,CANDLE_ANALYTICS -> Trigger.CLOSED_CANDLE;
            case DAILY_CONTEXT_ENTRY -> Trigger.CLOSED_CANDLE_WITH_PRIOR_CONTEXT;
            case UNIVERSE_ENTRY -> Trigger.COMPLETE_UNIVERSE_SNAPSHOT;
            case DELIVERY_ENTRY -> Trigger.CLOSED_CANDLE_WITH_DELIVERY_HISTORY;
            case BORROW_ENTRY -> Trigger.FRESH_BORROW_EVIDENCE_AND_CANDLE;
            case POSITION_CONTROL -> Trigger.POSITION_OR_CLOCK_EVENT;
            case PORTFOLIO_CONTROL -> Trigger.PORTFOLIO_SNAPSHOT;
            case EXECUTION_RESEARCH -> Trigger.ORDER_REVIEW;
            case EXISTING_RISK_GATE -> Trigger.EXISTING_RISK_EVENT;
            case CORPORATE_EVENT -> Trigger.VERIFIED_CORPORATE_EVENT;
            case MARKET_REGIME -> Trigger.VERIFIED_REGIME_SNAPSHOT;
            case MICROSTRUCTURE -> Trigger.VERIFIED_DEPTH_EVENT;
            case STATISTICAL_ARBITRAGE -> Trigger.MATCHED_HISTORICAL_UNIVERSE;
            case FUNDAMENTAL -> Trigger.FUNDAMENTAL_UPDATE;
            case FACTOR_PORTFOLIO -> Trigger.REBALANCE_SNAPSHOT;
            case MODEL_RESEARCH -> Trigger.OFFLINE_MODEL_RESEARCH;
            case DERIVATIVES -> Trigger.CONTRACT_SPECIFIC_SNAPSHOT;
        };
    }
}
