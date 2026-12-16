package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.flattrade.FlattradeOwnerSession;
import in.aitradingsystem.provider.flattrade.FlattradePiClient;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Explicit selected-broker account observation. Never substitutes another
 * account or confuses reported cash with spendable order margin.
 * The caller must supply the authenticated customer identity.
 */
@Service
public final class MindBrokerCapitalObservation {
    private final MindBrokerPreferenceService preferences;
    private final FlattradeOwnerSession flat;
    private final CustomerAngelOneSessionService angel;
    private final CustomerUpstoxOAuthService upstox;
    private final Clock clock;
    public MindBrokerCapitalObservation(MindBrokerPreferenceService preferences,
            FlattradeOwnerSession flat,CustomerAngelOneSessionService angel,
            CustomerUpstoxOAuthService upstox,Clock clock){
        this.preferences=preferences;this.flat=flat;this.angel=angel;this.upstox=upstox;this.clock=clock;
    }
    public enum Status { REPORTED, DISABLED, NOT_CONNECTED, UNAVAILABLE, STALE }
    public record Observation(UUID owner,String broker,Status status,Instant observedAt,
            Instant fetchedAt,String field,BigDecimal reportedInr){
        public boolean orderMarginVerified(){return false;}
        public boolean canAuthorizeCapital(){return false;}
        public boolean orderDispatchAuthorized(){return false;}
    }
    public Observation observe(UUID owner){
        Objects.requireNonNull(owner);
        var p=preferences.get(owner);
        if(p==null||!p.valid()||"NONE".equals(p.defaultBroker()))
            return unavailable(owner,"NONE",Status.DISABLED);
        String selected=p.defaultBroker();
        try{
            JsonNode data;Instant fetched;String field;
            switch(selected){
                case "UPSTOX" -> {
                    if(!upstox.status(owner).connected())return unavailable(owner,selected,Status.NOT_CONNECTED);
                    var r=upstox.funds(owner);data=r.data();fetched=r.fetchedAt();
                    if(!selected.equals(r.provider())||!successful(data))return unavailable(owner,selected,Status.UNAVAILABLE);
                    data=data==null?null:data.path("equity").path("available_margin");
                    field="equity.available_margin";
                }
                case "ANGEL_ONE" -> {
                    if(!angel.status(owner).connected())return unavailable(owner,selected,Status.NOT_CONNECTED);
                    var r=angel.funds(owner);data=r.data();fetched=r.fetchedAt();
                    if(!selected.equals(r.provider())||!successful(data))return unavailable(owner,selected,Status.UNAVAILABLE);
                    if(data.has("data"))data=data.get("data");
                    field=data!=null&&data.has("availablecash")?"availablecash":"availableCash";
                    data=data==null?null:data.get(field);
                }
                case "FLATTRADE" -> {
                    if(!flat.status(owner).connected())return unavailable(owner,selected,Status.NOT_CONNECTED);
                    data=flat.read(owner,FlattradePiClient.AccountRead.FUNDS);
                    // Local receipt time, not exchange or broker statement time.
                    fetched=clock.instant();
                    if(!successful(data))return unavailable(owner,selected,Status.UNAVAILABLE);
                    field="cash";data=data.get(field);
                }
                default -> {return unavailable(owner,selected,Status.DISABLED);}
            }
            Instant now=clock.instant();
            if(fetched==null||fetched.isAfter(now)||fetched.isBefore(now.minusSeconds(30)))
                return unavailable(owner,selected,Status.STALE);
            BigDecimal value=decimal(data);
            if(value==null)return unavailable(owner,selected,Status.UNAVAILABLE);
            return new Observation(owner,selected,Status.REPORTED,now,fetched,field,value);
        }catch(RuntimeException unavailable){
            return unavailable(owner,selected,Status.UNAVAILABLE);
        }
    }
    private Observation unavailable(UUID owner,String broker,Status status){
        return new Observation(owner,broker,status,clock.instant(),null,null,null);
    }
    static boolean successful(JsonNode root){
        return root!=null&&root.isObject()&&!root.has("emsg")
            &&(!root.has("stat")||"Ok".equals(root.path("stat").asText()))
            &&(!root.has("status")||(root.path("status").isBoolean()?root.path("status").asBoolean():
                "success".equalsIgnoreCase(root.path("status").asText())));
    }
    static BigDecimal decimal(JsonNode node){
        if(node==null||!(node.isNumber()||node.isTextual()))return null;
        String raw=node.asText().trim();
        if(raw.length()>40||!raw.matches("-?[0-9]+(\\.[0-9]+)?"))return null;
        try{return new BigDecimal(raw);}catch(NumberFormatException ex){return null;}
    }
}
