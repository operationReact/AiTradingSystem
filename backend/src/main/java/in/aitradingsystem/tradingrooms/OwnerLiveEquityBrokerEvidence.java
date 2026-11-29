package in.aitradingsystem.tradingrooms;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import in.aitradingsystem.provider.upstox.UpstoxRegisteredIpAssessment;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Owner-authorized operator diagnostics: fixed owner, bounded read-only calls, no raw account data. */
@Service
public class OwnerLiveEquityBrokerEvidence {
    private static final Set<String> ANGEL_POS=Set.of("exchange","symboltoken","producttype","netqty","realised");
    private static final Set<String> UPSTOX_POS=Set.of("exchange","instrument_token","product","quantity","realised");
    private static final Set<String> ANGEL_ORD=Set.of("orderid","ordertag","exchange","tradingsymbol",
        "transactiontype","quantity","price","producttype","ordertype","duration","filledshares","averageprice");
    private static final Set<String> UPSTOX_ORD=Set.of("order_id","tag","exchange","trading_symbol",
        "transaction_type","quantity","price","product","order_type","validity","status","filled_quantity","average_price");
    private final JdbcClient jdbc;
    private final CustomerAngelOneSessionService angel;
    private final CustomerUpstoxOAuthService upstox;
    private final Clock clock;
    private final String ownerSubject;
    private Instant retryAfter=Instant.EPOCH;

    public OwnerLiveEquityBrokerEvidence(JdbcClient jdbc,CustomerAngelOneSessionService angel,
        CustomerUpstoxOAuthService upstox,Clock clock,
        @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String ownerSubject) {
        this.jdbc=jdbc; this.angel=angel; this.upstox=upstox; this.clock=clock;
        this.ownerSubject=ownerSubject;
    }

    public record Book(String status,int count,List<String> observedRequiredKeys) {}
    public record Broker(String broker,boolean connected,String entitlement,String registeredIp,Book positions,Book orders) {}
    public record Evidence(String status,Instant evaluatedAt,List<Broker> brokers,boolean orderSubmitted) {}

    public synchronized Evidence probe() {
        Instant now=clock.instant();
        if (ownerSubject==null || ownerSubject.isBlank()) return result("OWNER_NOT_BOUND",now,List.of());
        if (now.isBefore(retryAfter)) return result("COOLDOWN",now,List.of());
        var owners=jdbc.sql("""
            SELECT DISTINCT u.id FROM app_auth_identity i JOIN app_user u ON u.id=i.user_id
             WHERE i.provider='cognito' AND i.subject=:subject
               AND u.status='ACTIVE' AND u.role='CUSTOMER'
            """).param("subject",ownerSubject).query(UUID.class).list();
        if (owners.size()!=1) return result("OWNER_NOT_UNIQUELY_BOUND",now,List.of());
        retryAfter=now.plus(Duration.ofMinutes(5));
        UUID owner=owners.getFirst();
        return result("READ_ONLY_EVIDENCE",now,List.of(angel(owner),upstox(owner)));
    }

    private Broker angel(UUID owner) {
        boolean connected=flag(()->angel.status(owner).connected());
        if (!connected) return offline("ANGEL_ONE");
        Book positions=read(()->nested(angel.positions(owner).data()),ANGEL_POS,true,false);
        Book orders=read(()->nested(angel.orders(owner).data()),ANGEL_ORD,false,true);
        return new Broker("ANGEL_ONE",true,"NOT_ESTABLISHED_BY_ACCOUNT_READ","OPERATOR_ATTESTATION_REQUIRED",positions,orders);
    }

    private Broker upstox(UUID owner) {
        boolean connected=flag(()->upstox.status(owner).connected());
        if (!connected) return offline("UPSTOX");
        String entitlement=flag(()->upstox.equityEntitlement(owner).supportsIntradayLimits())
            ? "INTRADAY_LIMITS_REPORTED" : "NOT_VERIFIED";
        String ip=flag(()->UpstoxRegisteredIpAssessment.assess(upstox.staticIps(owner).data()).registrationMatchesEc2())
            ? "REGISTERED_MATCH" : "NOT_VERIFIED";
        return new Broker("UPSTOX",true,entitlement,ip,
            read(()->upstox.positions(owner).data(),UPSTOX_POS,true,false),
            read(()->upstox.orders(owner).data(),UPSTOX_ORD,false,false));
    }

    private static boolean flag(Supplier<Boolean> call) {
        try { return Boolean.TRUE.equals(call.get()); } catch (RuntimeException unavailable) { return false; }
    }

    private static Book read(Supplier<JsonNode> call,Set<String> keys,boolean position,boolean angelOrder) {
        try { return inspect(call.get(),keys,position,angelOrder); }
        catch (RuntimeException unavailable) { return new Book("UNAVAILABLE",0,List.of()); }
    }

    static Book inspect(JsonNode rows,Set<String> keys,boolean position,boolean angelOrder) {
        if (rows==null || !rows.isArray() || rows.size()>500) return new Book("INVALID_RESPONSE",0,List.of());
        if (rows.isEmpty()) return new Book("EMPTY_NO_SCHEMA_EVIDENCE",0,List.of());
        var first=rows.get(0);
        if (!first.isObject()) return new Book("INVALID_RESPONSE",rows.size(),List.of());
        var observed=new java.util.TreeSet<String>();
        for (String key:keys) if (first.hasNonNull(key)) observed.add(key);
        if (angelOrder) {
            if (first.hasNonNull("orderstatus")) observed.add("orderstatus");
            if (first.hasNonNull("status")) observed.add("status");
        }
        boolean complete=observed.containsAll(keys)
            && (!angelOrder || observed.contains("orderstatus") || observed.contains("status"));
        // Presence of keys is evidence, not proof of executable or reconcilable orders.
        String status=complete?"REQUIRED_KEYS_PRESENT":"REQUIRED_KEYS_MISSING";
        if (complete && position) {
            boolean parsed=(keys.contains("symboltoken") ? LiveEquityPositionParser.angelOne(rows)
                : LiveEquityPositionParser.upstox(rows))!=null;
            if (!parsed) status="POSITION_PARSER_REJECTED";
        }
        return new Book(status,rows.size(),List.copyOf(observed));
    }

    private static JsonNode nested(JsonNode body) {
        return body==null || body.isArray()?body:body.path("data");
    }
    private static Broker offline(String broker) {
        var unavailable=new Book("NOT_CONNECTED",0,List.of());
        return new Broker(broker,false,"NOT_VERIFIED","NOT_VERIFIED",unavailable,unavailable);
    }
    private static Evidence result(String status,Instant now,List<Broker> brokers) {
        return new Evidence(status,now,brokers,false);
    }
}
