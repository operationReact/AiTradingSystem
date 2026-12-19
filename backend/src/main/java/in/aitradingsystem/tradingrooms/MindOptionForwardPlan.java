package in.aitradingsystem.tradingrooms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Duration;
import java.util.*;

/** Exact-contract, current-quote revalidation of a persisted independent research plan. */
final class MindOptionForwardPlan {
    private MindOptionForwardPlan(){}
    static JsonNode parse(String json){
        try{return new ObjectMapper().readTree(json);}
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid){return null;}
    }
    static BigDecimal anchor(JsonNode plan){
        if(plan==null||!plan.path("anchor").isNumber()||plan.path("anchor").decimalValue().signum()<=0)return null;
        return plan.path("anchor").decimalValue();
    }
    static boolean fresh(Instant evaluated,Instant bar,Instant now){
        return evaluated!=null&&now!=null&&!evaluated.isAfter(now)
            &&Duration.between(evaluated,now).compareTo(Duration.ofSeconds(90))<0
            &&FnoIntradayOptionResearchV1.freshClose(bar,now);
    }
    static List<java.time.LocalDate> expiries(JsonNode plan){
        if(plan==null||!plan.path("legs").isArray()||plan.path("legs").isEmpty()||plan.path("legs").size()>4)return List.of();
        var dates=new TreeSet<java.time.LocalDate>();
        try{
            for(var leg:plan.path("legs")){
                if(!leg.path("expiry").isTextual())return List.of();
                dates.add(java.time.LocalDate.parse(leg.path("expiry").asText()));
            }
        }catch(java.time.format.DateTimeParseException invalid){return List.of();}
        return List.copyOf(dates);
    }
    private record Listed(CustomerPaperFnoMarketController.Leg leg,BigDecimal strike,String expiry){}
    static List<FnoBasketPlan.Part> exactParts(JsonNode plan,CustomerPaperFnoMarketController.Market near,
            CustomerPaperFnoMarketController.Market far){
        if(anchor(plan)==null||!plan.path("legs").isArray()||plan.path("legs").isEmpty()||plan.path("legs").size()>4)return List.of();
        Map<String,Listed> current=new HashMap<>();
        for(var market:Arrays.asList(near,far)){
            if(market==null||market.strikes()==null||market.expiry()==null)continue;
            for(var strike:market.strikes()){
                if(strike==null||strike.strikePrice()==null)continue;
                for(var leg:Arrays.asList(strike.call(),strike.put())){
                    if(leg!=null&&leg.instrumentKey()!=null&&current.putIfAbsent(leg.instrumentKey(),
                        new Listed(leg,strike.strikePrice(),market.expiry().toString()))!=null)return List.of();
                }
            }
        }
        var parts=new ArrayList<FnoBasketPlan.Part>();
        var used=new HashSet<String>();
        for(var row:plan.path("legs")){
            String key=row.path("instrumentKey").asText(),side=row.path("side").asText();
            var found=current.get(key);
            if(found==null||!used.add(key)||!row.path("strike").isNumber()
                ||found.strike().compareTo(row.path("strike").decimalValue())!=0
                ||!found.expiry().equals(row.path("expiry").asText())
                ||!Objects.equals(found.leg().side(),row.path("optionType").asText())
                ||!row.path("lots").isIntegralNumber()||!row.path("lotSize").isIntegralNumber()
                ||!row.path("lots").canConvertToInt()||!row.path("lotSize").canConvertToInt()
                ||row.path("lotSize").intValue()!=found.leg().lotSize())return List.of();
            int lots=row.path("lots").intValue();
            if(lots<1||lots>2||!Set.of("BUY","SELL").contains(side))return List.of();
            boolean buy="BUY".equals(side);
            var old=row.path(buy?"ask":"bid");
            var price=buy?found.leg().ask():found.leg().bid();
            if(!old.isNumber()||old.decimalValue().signum()<=0||price==null||price.signum()<=0)return List.of();
            // A changed quote is not a license to chase it. The fresh structure also
            // must pass the existing spread, depth, Greeks, risk and lease checks.
            var limit=old.decimalValue().multiply(new BigDecimal(buy?"1.05":"0.95"));
            if(buy?price.compareTo(limit)>0:price.compareTo(limit)<0)return List.of();
            parts.add(new FnoBasketPlan.Part(found.leg(),found.strike(),buy?lots:-lots));
        }
        return List.copyOf(parts);
    }
}
