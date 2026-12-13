package in.aitradingsystem.marketdata;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** One routing policy. Configured preference is not proof of an implemented or authorized adapter. */
@Component
public final class BrokerCapabilityRegistry {
    public enum Broker { UPSTOX, ANGEL_ONE, FLATTRADE }
    public enum Capability {
        LIVE_EQUITY, INTRADAY_CANDLES, SESSION_RECOVERY, HISTORICAL_CANDLES,
        MARKET_DEPTH, FNO_FEED, OPTION_CHAIN, OPTION_GREEKS, ORDER_EXECUTION
    }
    public record Route(Capability capability, Broker primary, Broker fallback) {
        public List<Broker> candidates() {
            return fallback == null ? List.of(primary) : List.of(primary,fallback);
        }
    }
    private final Map<Capability,Route> routes;
    public BrokerCapabilityRegistry(Environment env) {
        var values=new EnumMap<Capability,Route>(Capability.class);
        for(var capability:Capability.values()){
            boolean execution=capability==Capability.ORDER_EXECUTION;
            Broker primary=parse(env.getProperty("MINTTICK_CAPABILITY_"+capability+"_PRIMARY",
                    execution?"FLATTRADE":"UPSTOX"),false);
            String defaultFallback=switch(capability){
                case LIVE_EQUITY,INTRADAY_CANDLES,SESSION_RECOVERY,HISTORICAL_CANDLES,MARKET_DEPTH -> "ANGEL_ONE";
                default -> "NONE";
            };
            Broker fallback=parse(env.getProperty("MINTTICK_CAPABILITY_"+capability+"_FALLBACK",defaultFallback),true);
            if(primary==fallback||execution&&fallback!=null)
                throw new IllegalArgumentException("Invalid capability routing: "+capability);
            values.put(capability,new Route(capability,primary,fallback));
        }
        routes=Map.copyOf(values);
    }
    private static Broker parse(String raw,boolean optional){
        if(raw==null)throw new IllegalArgumentException("Missing broker configuration");
        String value=raw.trim().toUpperCase(Locale.ROOT);
        if(optional&&"NONE".equals(value))return null;
        return Broker.valueOf(value);
    }
    public Route route(Capability capability){return routes.get(capability);}
    public List<Route> routes(){return java.util.Arrays.stream(Capability.values()).map(routes::get).toList();}
}
