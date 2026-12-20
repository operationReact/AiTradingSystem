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
          "minttick.mind.auto-paper-rooms.enabled"},
    havingValue="true")
public class MindAutoPaperRoomProvisioner {
    private static final Logger LOG=LoggerFactory.getLogger(MindAutoPaperRoomProvisioner.class);
    record Spec(String name,String focus,String engine,String legacy,String scope) {}
    static final List<Spec> ROOMS=List.of(
        new Spec("Options Intraday","INTRADAY","OPTIONS_INTRADAY","Mind Auto · F&O Intraday","FNO"),
        new Spec("Options Positional","SWING","OPTIONS_POSITIONAL","Mind Auto · F&O Positional","FNO"));
    static final List<Spec> RESEARCH_ROOMS=List.of(
        new Spec("Equity Intraday","INTRADAY","EQUITY_INTRADAY","Intraday","EQUITY"),
        new Spec("Equity Swing","SWING","EQUITY_SWING","","EQUITY"),
        new Spec("Equity Positional","LONG_TERM","EQUITY_POSITIONAL","","EQUITY"),
        new Spec("Futures Intraday","INTRADAY","FUTURES_INTRADAY","","FNO"),
        new Spec("Futures Positional","SWING","FUTURES_POSITIONAL","","FNO"),
        new Spec("Multibagger","LONG_TERM","MULTIBAGGER","","EQUITY"));
    private MindRoomArchiveService archive;
    @org.springframework.beans.factory.annotation.Autowired
    void setArchive(MindRoomArchiveService archive){this.archive=archive;}
    // Compatibility seed only; managed option orders can allocate additional credit on demand.
    static final long BUDGET_INR=1000L;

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
        boolean exists=jdbc.sql("SELECT EXISTS(SELECT 1 FROM app_user WHERE id=:id AND role='CUSTOMER' AND status='ACTIVE')")
            .param("id",owner).query(Boolean.class).single();
        if(!exists) return;
        for(Spec spec:java.util.stream.Stream.concat(ROOMS.stream(),RESEARCH_ROOMS.stream()).toList()){
            try { ensure(owner,spec); }
            catch(RuntimeException failure) {
                LOG.info("Mind auto PAPER room {} not ready: {}",spec.name(),failure.getMessage());
            }
        }
        if(archive!=null)try{archive.retireLegacy(owner);}
        catch(RuntimeException failure){LOG.warn("Legacy PAPER room retirement deferred",failure);}
    }

    void ensure(UUID owner,Spec spec) {
        UUID room=jdbc.sql("""
            SELECT id FROM customer_trading_room
            WHERE user_id=:owner AND mode='PAPER' AND market_scope=:scope AND focus=:focus AND archived_at IS NULL
              AND (mind_engine=:engine OR (mind_engine IS NULL AND name IN (:name,:legacy)))
            ORDER BY CASE WHEN mind_engine=:engine THEN 0 WHEN name=:legacy THEN 1 ELSE 2 END,created_at,id LIMIT 1
            """).param("owner",owner).param("name",spec.name()).param("legacy",spec.legacy()).param("scope",spec.scope()).param("focus",spec.focus()).param("engine",spec.engine())
            .query(UUID.class).optional().orElse(null);
        if(room==null){
            room=UUID.randomUUID();
            jdbc.sql("""
                INSERT INTO customer_trading_room
                  (id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope,status,mind_engine)
                VALUES(:id,:owner,:name,:focus,:budget,'BALANCED','PAPER',:scope,'DRAFT',:engine)
                ON CONFLICT DO NOTHING
                """).param("id",room).param("owner",owner).param("name",spec.name())
                .param("focus",spec.focus()).param("budget",ROOMS.contains(spec)?BUDGET_INR:1000L)
                .param("scope",spec.scope()).param("engine",spec.engine()).update();
            LOG.info("Created Mind auto PAPER room {}",spec.name());
        }
        int bound=jdbc.sql("""
            UPDATE customer_trading_room SET mind_engine=:engine,name=:name,updated_at=NOW()
            WHERE id=:room AND user_id=:owner AND mode='PAPER' AND archived_at IS NULL
              AND (mind_engine IS NULL OR mind_engine=:engine)
            """).param("engine",spec.engine()).param("name",spec.name()).param("room",room).param("owner",owner).update();
        if(bound!=1)return;
        // All canonical PAPER workspaces are immediately usable for simulation.
        // This does not enable an automated execution path for research-only engines.
        wallets.activateManaged(owner,room);
        if(!ROOMS.contains(spec))return;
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
