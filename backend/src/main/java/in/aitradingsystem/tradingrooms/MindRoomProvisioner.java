package in.aitradingsystem.tradingrooms;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Creates planning rooms only. Execution engines must opt in independently. */
@Component
@ConditionalOnProperty(name="minttick.mind.room-provisioning.enabled", havingValue="true")
public class MindRoomProvisioner {
    private static final Logger LOG=LoggerFactory.getLogger(MindRoomProvisioner.class);
    record Spec(String kind,String label,String scope,String focus) {}
    static final List<Spec> SPECS=List.of(
        new Spec("EQUITY_INTRADAY","Equity Intraday","EQUITY","INTRADAY"),
        new Spec("EQUITY_SWING","Equity Swing","EQUITY","SWING"),
        new Spec("EQUITY_POSITIONAL","Equity Positional","EQUITY","SWING"),
        new Spec("EQUITY_MULTIBAGGER","Multibagger","EQUITY","LONG_TERM"),
        new Spec("OPTIONS_INTRADAY","Options Intraday","FNO","INTRADAY"),
        new Spec("OPTIONS_POSITIONAL","Options Positional","FNO","SWING"),
        new Spec("FUTURES_INTRADAY","Futures Intraday","FNO","INTRADAY"),
        new Spec("FUTURES_POSITIONAL","Futures Positional","FNO","SWING"));
    private final JdbcClient jdbc;
    private final CustomerPaperWalletService wallets;
    private final ObjectProvider<CustomerMindFnoPaperAutomationService> options;
    private final String ownerId;
    public MindRoomProvisioner(JdbcClient jdbc,CustomerPaperWalletService wallets,
            ObjectProvider<CustomerMindFnoPaperAutomationService> options,
            @Value("${minttick.owner-feed.user-id:}") String ownerId) {
        this.jdbc=jdbc;this.wallets=wallets;this.options=options;this.ownerId=ownerId;
    }
    @Scheduled(initialDelay=45000,fixedDelay=300000)
    public void ensure() {
        UUID owner;
        try {owner=UUID.fromString(ownerId);} catch(RuntimeException invalid) {return;}
        if(!Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS(SELECT 1 FROM app_user WHERE id=:id AND status='ACTIVE' AND role='CUSTOMER')")
                .param("id",owner).query(Boolean.class).single())) return;
        for(var mode:List.of("PAPER","LIVE")) for(var spec:SPECS) {
            try {ensure(owner,mode,spec);} catch(RuntimeException ex) {
                LOG.warn("Mind room {} {} unavailable: {}",mode,spec.kind(),ex.getClass().getSimpleName());
            }
        }
    }
    void ensure(UUID owner,String mode,Spec spec) {
        String name="Mind Auto · "+spec.label()+" · "+mode;
        UUID room=jdbc.sql("""
            SELECT id FROM customer_trading_room WHERE user_id=:owner AND name=:name AND mode=:mode
              AND room_kind=:kind AND market_scope=:scope AND focus=:focus
            """).param("owner",owner).param("name",name).param("mode",mode)
            .param("kind",spec.kind()).param("scope",spec.scope()).param("focus",spec.focus())
            .query(UUID.class).optional().orElse(null);
        if(room==null) {
            room=jdbc.sql("""
                INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,market_scope,status,room_kind)
                VALUES(:id,:owner,:name,:focus,:budget,'BALANCED',:mode,:scope,'DRAFT',:kind)
                ON CONFLICT DO NOTHING RETURNING id
                """).param("id",UUID.randomUUID()).param("owner",owner).param("name",name)
                .param("focus",spec.focus()).param("mode",mode).param("scope",spec.scope())
                .param("kind",spec.kind()).param("budget",spec.kind().startsWith("OPTIONS_")?1_000_000:20_000)
                .query(UUID.class).optional().orElse(null);
        }
        if(room!=null && "PAPER".equals(mode)) {
            wallets.activate(owner,room);
            if(spec.kind().startsWith("OPTIONS_") && options.getIfAvailable()!=null && !Boolean.TRUE.equals(jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM mind_fno_paper_automation WHERE room_id=:room)
                """).param("room",room).query(Boolean.class).single())) {
                wallets.setPaused(owner,room,false);
                options.getObject().setEnabled(owner,room,true);
            }
        }
    }
}
