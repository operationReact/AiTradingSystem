package in.aitradingsystem.mind;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Restricts the configured owner's Mind proposals; never grants execution. */
@Component
public class MindOwnerBrokerGuard {
    private final MindBrokerPreferenceService preferences;
    private final JdbcClient jdbc;
    private final String ownerSubject;
    public MindOwnerBrokerGuard(MindBrokerPreferenceService preferences, JdbcClient jdbc,
            @Value("${MINTTICK_FLATTRADE_OWNER_SUB:${MINTTICK_ANGEL_ONE_OWNER_SUB:}}") String ownerSubject) {
        this.preferences=preferences; this.jdbc=jdbc; this.ownerSubject=ownerSubject;
    }
    private boolean isOwner(Authentication auth) {
        return !ownerSubject.isBlank() && auth instanceof JwtAuthenticationToken jwt
                && ownerSubject.equals(jwt.getToken().getSubject());
    }
    public void requireBroker(Authentication auth,UUID owner,String broker) {
        if (isOwner(auth)) requireCompatible(preferences.get(owner),broker);
    }
    public void requireRoom(Authentication auth,UUID owner,UUID room) {
        if (!isOwner(auth)) return;
        var preference=preferences.get(owner);
        requireAvailableAdapter(preference);
        String broker=jdbc.sql("""
            SELECT broker FROM customer_live_room_broker
             WHERE room_id=:room AND user_id=:owner
            """).param("room",room).param("owner",owner).query(String.class).optional().orElse(null);
        requireCompatible(preference,broker);
    }
    public void requireProposal(Authentication auth,UUID owner,UUID room,UUID proposal) {
        if (!isOwner(auth)) return;
        requireRoom(auth,owner,room);
        String broker=jdbc.sql("""
            SELECT selected_broker FROM customer_live_equity_strategy_proposal
             WHERE proposal_id=:proposal AND live_room_id=:room AND user_id=:owner
            """).param("proposal",proposal).param("room",room).param("owner",owner)
            .query(String.class).optional().orElse(null);
        requireCompatible(preferences.get(owner),broker);
    }
    private static void requireAvailableAdapter(MindBrokerPreferenceService.Preference p) {
        if (!p.valid() || "NONE".equals(p.defaultBroker()))
            throw conflict("MIND_ACCOUNT_DISABLED");
        if ("FLATTRADE".equals(p.defaultBroker()))
            throw conflict("MIND_FLATTRADE_ORDER_ADAPTER_UNAVAILABLE");
    }
    static void requireCompatible(MindBrokerPreferenceService.Preference p,String broker) {
        requireAvailableAdapter(p);
        if (!p.defaultBroker().equals(broker)) throw conflict("MIND_SELECTED_BROKER_MISMATCH");
    }
    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT,reason);
    }
}
