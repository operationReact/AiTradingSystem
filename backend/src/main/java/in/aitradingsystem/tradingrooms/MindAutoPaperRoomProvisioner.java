package in.aitradingsystem.tradingrooms;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hands-off PAPER testing: keeps one funded F&O PAPER room per horizon for the
 * owner and opts it into Mind automation once, so results are recorded without
 * any manual room setup. Virtual money only; never creates or touches LIVE rooms.
 * If the owner later switches a room's automation off, that choice is kept.
 */
@Component
@ConditionalOnProperty(
    name={"minttick.upstox-fno.paper-enabled","minttick.upstox-fno.v3-feed-enabled",
          "minttick.mind.auto-paper-rooms.legacy-enabled"},
    havingValue="true")
public class MindAutoPaperRoomProvisioner {
    private static final Logger LOG=LoggerFactory.getLogger(MindAutoPaperRoomProvisioner.class);
    record Spec(String name,String focus) {}
    static final List<Spec> ROOMS=List.of(
        new Spec("Mind Auto · F&O Intraday","INTRADAY"),
        new Spec("Mind Auto · F&O Positional","SWING"));
    static final long BUDGET_INR=1_000_000L;

    private final JdbcClient jdbc;
    private final CustomerPaperWalletService wallets;
    private final CustomerMindFnoPaperAutomationService automation;
    private final String ownerId;

    public MindAutoPaperRoomProvisioner(JdbcClient jdbc,CustomerPaperWalletService wallets,
            CustomerMindFnoPaperAutomationService automation,
            @Value("${minttick.owner-feed.user-id:}") String ownerId) {
        this.jdbc=jdbc;this.wallets=wallets;this.automation=automation;this.ownerId=ownerId;
    }

    @Scheduled(initialDelay=30_000,fixedDelay=300_000)
    public void ensure() {
        UUID owner;
        try { owner=UUID.fromString(ownerId); } catch(RuntimeException invalid) { return; }
        boolean exists=jdbc.sql("SELECT EXISTS(SELECT 1 FROM app_user WHERE id=:id)")
            .param("id",owner).query(Boolean.class).single();
        if(!exists) return;
        for(Spec spec:ROOMS){
            try { ensure(owner,spec); }
            catch(RuntimeException failure) {
                LOG.info("Mind auto PAPER room {} not ready: {}",spec.name(),failure.getMessage());
            }
        }
    }

    void ensure(UUID owner,Spec spec) {
        UUID room=jdbc.sql("""
            SELECT id FROM customer_trading_room
            WHERE user_id=:owner AND name=:name AND mode='PAPER' AND market_scope='FNO'
            """).param("owner",owner).param("name",spec.name())
            .query(UUID.class).optional().orElse(null);
        if(room==null){
            room=UUID.randomUUID();
            jdbc.sql("""
                INSERT INTO customer_trading_room
                  (id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope,status)
                VALUES(:id,:owner,:name,:focus,:budget,'BALANCED','PAPER','FNO','DRAFT')
                ON CONFLICT DO NOTHING
                """).param("id",room).param("owner",owner).param("name",spec.name())
                .param("focus",spec.focus()).param("budget",BUDGET_INR).update();
            LOG.info("Created Mind auto PAPER room {}",spec.name());
        }
        wallets.activate(owner,room);
        boolean optedBefore=jdbc.sql(
            "SELECT EXISTS(SELECT 1 FROM mind_fno_paper_automation WHERE room_id=:room)")
            .param("room",room).query(Boolean.class).single();
        if(!optedBefore){
            wallets.setPaused(owner,room,false);
            automation.setEnabled(owner,room,true);
            LOG.info("Enabled Mind F&O PAPER automation for {}",spec.name());
        }
    }
}
