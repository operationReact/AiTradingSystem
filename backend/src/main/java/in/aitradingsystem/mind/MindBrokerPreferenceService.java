package in.aitradingsystem.mind;

import com.fasterxml.jackson.databind.JsonNode;
import in.aitradingsystem.provider.angelone.CustomerAngelOneSessionService;
import in.aitradingsystem.provider.flattrade.FlattradeOwnerSession;
import in.aitradingsystem.provider.flattrade.FlattradePiClient;
import in.aitradingsystem.provider.upstox.CustomerUpstoxOAuthService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Owner account context only; the centralized research feed and order authority are separate. */
@Service
public class MindBrokerPreferenceService {
    public record Preference(String defaultBroker, Boolean flattradeEnabled,
            Boolean angelOneEnabled, Boolean upstoxEnabled) {
        public boolean valid() {
            if (defaultBroker == null || flattradeEnabled == null
                    || angelOneEnabled == null || upstoxEnabled == null) return false;
            return switch (defaultBroker) {
                case "NONE" -> true;
                case "FLATTRADE" -> flattradeEnabled;
                case "ANGEL_ONE" -> angelOneEnabled;
                case "UPSTOX" -> upstoxEnabled;
                default -> false;
            };
        }
    }
    public record Context(String broker, String status, Integer holdingsCount,
                          boolean executionAuthorized) {}
    static final Preference DEFAULT = new Preference("FLATTRADE", true, false, false);
    private final JdbcClient jdbc;
    private final FlattradeOwnerSession flattrade;
    private final CustomerAngelOneSessionService angel;
    private final CustomerUpstoxOAuthService upstox;

    public MindBrokerPreferenceService(JdbcClient jdbc, FlattradeOwnerSession flattrade,
            CustomerAngelOneSessionService angel, CustomerUpstoxOAuthService upstox) {
        this.jdbc = jdbc;
        this.flattrade = flattrade;
        this.angel = angel;
        this.upstox = upstox;
    }

    public Preference get(UUID owner) {
        return jdbc.sql("""
            SELECT default_broker,flattrade_enabled,angel_one_enabled,upstox_enabled
              FROM mind_owner_broker_preference WHERE owner_id=:owner
            """).param("owner",owner).query((rs,row)->new Preference(
                rs.getString("default_broker"),rs.getBoolean("flattrade_enabled"),
                rs.getBoolean("angel_one_enabled"),rs.getBoolean("upstox_enabled")))
            .optional().orElse(DEFAULT);
    }

    public Preference save(UUID owner, Preference p) {
        if (p == null || !p.valid())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid Mind broker preference");
        jdbc.sql("""
            INSERT INTO mind_owner_broker_preference
              (owner_id,default_broker,flattrade_enabled,angel_one_enabled,upstox_enabled)
            VALUES (:owner,:broker,:flat,:angel,:upstox)
            ON CONFLICT (owner_id) DO UPDATE SET default_broker=EXCLUDED.default_broker,
              flattrade_enabled=EXCLUDED.flattrade_enabled,
              angel_one_enabled=EXCLUDED.angel_one_enabled,
              upstox_enabled=EXCLUDED.upstox_enabled,updated_at=NOW()
            """).param("owner",owner).param("broker",p.defaultBroker())
            .param("flat",p.flattradeEnabled()).param("angel",p.angelOneEnabled())
            .param("upstox",p.upstoxEnabled()).update();
        return get(owner);
    }

    /** Only the configured default is read; no fallback when disabled or disconnected. */
    public Context context(UUID owner) {
        String selected = get(owner).defaultBroker();
        try {
            JsonNode rows;
            switch (selected) {
                case "FLATTRADE" -> {
                    if (!flattrade.status(owner).connected()) return unavailable(selected,"NOT_CONNECTED");
                    rows = flattrade.read(owner,FlattradePiClient.AccountRead.HOLDINGS);
                }
                case "ANGEL_ONE" -> {
                    if (!angel.status(owner).connected()) return unavailable(selected,"NOT_CONNECTED");
                    rows = angel.holdings(owner).data();
                }
                case "UPSTOX" -> {
                    if (!upstox.status(owner).connected()) return unavailable(selected,"NOT_CONNECTED");
                    rows = upstox.holdings(owner).data();
                }
                default -> { return unavailable("NONE","DISABLED"); }
            }
            Integer count = holdingsCount(rows);
            return count == null ? unavailable(selected,"HOLDINGS_UNAVAILABLE")
                : new Context(selected,"READ_VERIFIED",count,false);
        } catch (RuntimeException unavailable) {
            return unavailable(selected,"HOLDINGS_UNAVAILABLE");
        }
    }

    static Integer holdingsCount(JsonNode rows) {
        if (rows != null && rows.isObject()) {
            if (rows.has("stat") && !"Ok".equals(rows.path("stat").asText())) return null;
            if (rows.has("status") && !rows.path("status").isBoolean()
                    && !"success".equalsIgnoreCase(rows.path("status").asText())) return null;
            if (rows.path("status").isBoolean() && !rows.path("status").asBoolean()) return null;
            rows = rows.has("holdings") ? rows.get("holdings") : rows.get("data");
            if (rows != null && rows.isObject()) rows = rows.get("holdings");
        }
        if (rows == null || !rows.isArray()) return null;
        for (JsonNode row : rows) if (!row.isObject() || row.isEmpty()
                || row.has("emsg") || (row.has("stat") && !"Ok".equals(row.path("stat").asText()))) return null;
        return rows.size();
    }

    private static Context unavailable(String broker,String status) {
        return new Context(broker,status,null,false);
    }
}
